package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.gpu.fragment.FragmentKernels;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * Visual rigid fragments. Share a session across instances. Except precompile(), all GPU
 * operations run on the render thread outside a pass. The prepared Draw is used inside a pass.
 * No world edits, external physics adapters, GPU readback or blocking waits.
 */
public final class GpuFragments implements AutoCloseable {
    public static final LumenVertexFormat FORMAT = LumenVertexFormat.builder()
            .addAttribute("PositionBody", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("NormalMaterial", LumenGpuFormat.RGBA32_FLOAT)
            .addAttribute("UvInterior", LumenGpuFormat.RGBA32_FLOAT).build();

    /** Gravity is positive down. A positive breakImpulse pins each shard until a sufficient hit. */
    public record Settings(float gravity, float floorY, float restitution, float friction, float drag,
                           float breakImpulse, float lifetime) {
        public static final Settings DEFAULT = new Settings(9.81f, 0, .32f, .55f, .18f, 0, 15);
        public Settings {
            if (!(gravity >= 0 && gravity <= 256 && Math.abs(floorY) <= 4096 && restitution >= 0
                    && restitution <= 1 && friction >= 0 && friction <= 4 && drag >= 0 && drag <= 128
                    && breakImpulse >= 0 && breakImpulse <= 1e7 && lifetime > 0 && lifetime <= 3600))
                throw new IllegalArgumentException("Invalid fragment physics settings");
        }
    }

    /** Per-body linear and radial impulses with smooth cubic distance falloff, in mass * blocks/s. */
    public record Kick(Point point, float radius, Point impulse, float radial) {
        public static final Kick NONE = new Kick(Point.ZERO, 0, Point.ZERO, 0);
        public Kick {
            if (!(point.maxAbs() <= 4096 && radius >= 0 && radius <= 8192 && impulse.maxAbs() <= 1e7
                    && Math.abs(radial) <= 1e7))
                throw new IllegalArgumentException("Invalid fragment impulse");
        }
    }

    /** Static local-space collision shape. The host snapshots Minecraft voxel boxes before upload. */
    public record Box(Point min, Point max) {
        public Box {
            if (min.maxAbs() > 4096 || max.maxAbs() > 4096
                    || min.x() >= max.x() || min.y() >= max.y() || min.z() >= max.z())
                throw new IllegalArgumentException("Invalid fragment obstacle");
        }
    }

    /** Borrowed interleaved SSBO/VBO. Consume before the next update. Never close the underlying buffer. */
    public record Draw(LumenGpuBufferSlice vertices, int vertexCount) {
        public Draw {
            if (vertexCount < 3 || vertexCount % 3 != 0 || vertices.length() != 48L * vertexCount)
                throw new IllegalArgumentException("Invalid fragment triangle buffer");
        }

        /** Set the pipeline with FORMAT at slot zero and bind host material uniforms first. */
        public void submit(LumenRenderPass pass) {
            pass.setVertexBuffer(0, vertices);
            pass.draw(vertexCount, 1, 0, 0);
        }
    }

    private final LumenGpuDevice device;
    private final ComputeRuntime runtime;
    private final ComputeKernel step, transform, bonds, inherit;
    private @Nullable ComputeKernel triangleStep;
    private final ArrayDeque<ComputeKernel> kernels = new ArrayDeque<>();
    private final Set<Instance> instances = new HashSet<>();
    private final long budget;
    private long reserved, pending;
    private boolean closed;

    public static void precompile() { FragmentKernels.compile(); }
    /** Optional worker-side warmup. The default session never compiles the triangle shader. */
    public static void precompileTriangles() { FragmentKernels.compileTriangles(); }
    public static boolean supported() {
        LumenGpu.assertOnRenderThread();
        return ComputeRuntime.supportsStorageBufferKernels(LumenGpu.getDevice());
    }
    public static GpuFragments open() { return open(64L << 20); }
    public static GpuFragments open(long maxDeviceBytes) {
        if (maxDeviceBytes < 1 || maxDeviceBytes > (1L << 30))
            throw new IllegalArgumentException("Invalid fragment device budget");
        if (!supported()) throw new UnsupportedOperationException("Fragments require storage-buffer compute");
        return new GpuFragments(maxDeviceBytes);
    }

    private GpuFragments(long maxDeviceBytes) {
        budget = maxDeviceBytes;
        device = LumenGpu.getDevice();
        var programs = FragmentKernels.compile();
        runtime = ComputeRuntime.create(device);
        try {
            kernels.addFirst(step = runtime.createKernel(programs.step()));
            kernels.addFirst(transform = runtime.createKernel(programs.transform()));
            kernels.addFirst(bonds = runtime.createKernel(programs.bonds()));
            kernels.addFirst(inherit = runtime.createKernel(programs.inherit()));
        } catch (RuntimeException | Error e) {
            releaseKernels();
            throw e;
        }
    }

    private void releaseKernels() {
        if (kernels.isEmpty()) runtime.close();
        else {
            try { kernels.removeFirst().close(); }
            finally { releaseKernels(); }
        }
    }

    private void checkDevice() {
        LumenGpu.assertOnRenderThread();
        if (closed || LumenGpu.getDevice() != device) throw new IllegalStateException("Inactive fragment device");
    }

    public long reservedBytes() { checkDevice(); return reserved; }
    public long pendingReleaseBytes() { checkDevice(); return pending; }

    public Instance upload(PreparedFragments data, Settings settings, List<Box> obstacles) {
        return install(data, settings, obstacles, null);
    }

    /** Use the rendered triangles for fragment pairs and voxel obstacles, retaining the exact floor support. */
    public Instance upload(PreparedFragments data, Settings settings, List<Box> obstacles, TriangleContacts contacts) {
        return install(data, settings, obstacles, Objects.requireNonNull(contacts));
    }

    private Instance install(PreparedFragments data, Settings settings, List<Box> obstacles,
                             @Nullable TriangleContacts contacts) {
        checkDevice();
        Objects.requireNonNull(settings);
        if (contacts != null) contacts.validate(data);
        for (var body : data.fragments()) {
            if (!(body.solid() instanceof TriangleShell)) continue;
            if (contacts == null) throw new IllegalArgumentException("Open shells require TriangleContacts");
        }
        if (data.fragments().size() > FragmentKernels.GROUP)
            throw new IllegalArgumentException("Fragment contacts require a single compute workgroup");
        if (obstacles.size() > 64) throw new IllegalArgumentException("At most 64 obstacle boxes");
        List<Box> snapshot = List.copyOf(obstacles);
        long size = data.deviceBytes() + 32L * Math.max(1, snapshot.size());
        if (size > budget - reserved - pending || instances.size() >= 256)
            throw new IllegalArgumentException("Fragment session budget exhausted");
        if ((data.vertexCount() + FragmentKernels.GROUP - 1) / FragmentKernels.GROUP > runtime.maxWorkGroups(0))
            throw new IllegalArgumentException("Fragment dispatch exceeds device capacity");
        if (contacts != null && triangleStep == null) {
            triangleStep = runtime.createKernel(FragmentKernels.compileTriangles());
            kernels.addFirst(triangleStep);
        }
        var instance = new Instance(data, settings, snapshot, size, contacts);
        instances.add(instance);
        reserved += size;
        return instance;
    }

    // Splitting only constrained steps bounds the position drift from a single Jacobi solve.
    // Keep the normal free-fragment path at one dispatch, even when the host ticks at 30 Hz.
    static int substeps(float seconds, boolean constrained) {
        if (!(seconds > 0 && seconds <= 1f / 30)) throw new IllegalArgumentException("Use steps of at most 1/30 s");
        return constrained ? Math.min(4, (int) Math.ceil(seconds * 120f)) : 1;
    }

    public final class Instance implements AutoCloseable {
        private final Settings settings;
        private final @Nullable TriangleContacts contacts;
        private final ComputeKernel motion;
        private final PreparedFragments prepared;
        private final List<Box> obstacles;
        private final int count;
        private final long size;
        private final ArrayDeque<LumenGpuBuffer> buffers = new ArrayDeque<>();
        private final LumenGpuBufferSlice[] states = new LumenGpuBufferSlice[2];
        private final ComputeBindings[] updates = new ComputeBindings[2], transforms = new ComputeBindings[2];
        private final ComputeBindings[] constraints = new ComputeBindings[2];
        private final ByteBuffer controlBytes = ByteBuffer.allocateDirect(64).order(ByteOrder.LITTLE_ENDIAN);
        private final LumenGpuBufferSlice controls, bodies;
        private final Draw draw;
        private int current;
        private double age;
        private float lastDt = -1, lastAssembly = -1;
        private Kick lastKick = Kick.NONE;
        private boolean dirty = true, released;

        private Instance(PreparedFragments data, Settings settings, List<Box> obstacles, long size,
                         @Nullable TriangleContacts contacts) {
            this.settings = settings;
            this.contacts = contacts;
            this.motion = contacts == null ? step : Objects.requireNonNull(triangleStep);
            this.prepared = data;
            this.obstacles = obstacles;
            this.size = size;
            count = data.fragments().size();
            try {
                bodies = uploadData("Bodies", data.bodies);
                var hulls = uploadData("Hull", data.hulls);
                var mesh = uploadData("Bind", data.vertices);
                var boxData = ByteBuffer.allocateDirect(Math.max(1, obstacles.size()) * 32).order(ByteOrder.LITTLE_ENDIAN);
                for (Box box : obstacles) {
                    PreparedFragments.vec(boxData, box.min, 0);
                    PreparedFragments.vec(boxData, box.max, 0);
                }
                // A zero-sized sentinel is ignored by the shader when the obstacle list is empty.
                var boxes = uploadData("Boxes", boxData.rewind());
                states[0] = uploadData("Initial", data.state);
                states[1] = allocate("Alternate", data.state.remaining(), LumenGpuBuffer.USAGE_COPY_SRC);
                controls = allocate("Controls", 64, LumenGpuBuffer.USAGE_COPY_DST);
                var output = allocate("Triangles", data.vertices.remaining(),
                        LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_COPY_SRC);
                draw = new Draw(output, data.vertexCount());
                for (int i = 0; i < 2; i++) {
                    var update = ComputeBindings.builder()
                            .storage("Bodies", bodies, ComputeAccess.READ_ONLY)
                            .storage("Points", hulls, ComputeAccess.READ_ONLY)
                            .storage("Previous", states[i], ComputeAccess.READ_ONLY)
                            .storage("Controls", controls, ComputeAccess.READ_ONLY)
                            .storage("Boxes", boxes, ComputeAccess.READ_ONLY)
                            .storage("Next", states[1-i], ComputeAccess.WRITE_ONLY);
                    if (contacts != null) update.storage("BindVertices", mesh, ComputeAccess.READ_ONLY);
                    updates[i] = update.build();
                    transforms[i] = ComputeBindings.builder()
                            .storage("BindVertices", mesh, ComputeAccess.READ_ONLY)
                            .storage("Poses", states[i], ComputeAccess.READ_ONLY)
                            .storage("DrawVertices", output, ComputeAccess.WRITE_ONLY).build();
                    if (!data.bonds().isEmpty()) constraints[i] = ComputeBindings.builder()
                            .storage("Bodies", bodies, ComputeAccess.READ_ONLY)
                            .storage("Previous", states[i], ComputeAccess.READ_ONLY)
                            .storage("Controls", controls, ComputeAccess.READ_ONLY)
                            .storage("Next", states[1-i], ComputeAccess.WRITE_ONLY).build();
                }
            } catch (RuntimeException | Error e) {
                releaseBuffers();
                throw e;
            }
        }

        private LumenGpuBufferSlice uploadData(String label, ByteBuffer data) {
            if (data.remaining() > runtime.maxStorageBufferBytes()) throw new IllegalArgumentException("SSBO too large");
            var buffer = device.createBuffer(() -> "Fragments " + label,
                    LumenGpuBuffer.USAGE_STORAGE | LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_COPY_SRC,
                    data.duplicate().order(ByteOrder.LITTLE_ENDIAN));
            buffers.addFirst(buffer);
            return buffer.slice();
        }

        private LumenGpuBufferSlice allocate(String label, int bytes, int usage) {
            if (bytes > runtime.maxStorageBufferBytes()) throw new IllegalArgumentException("SSBO too large");
            var buffer = device.createBuffer(() -> "Fragments " + label, LumenGpuBuffer.USAGE_STORAGE | usage, bytes);
            buffers.addFirst(buffer);
            return buffer.slice();
        }

        private void check() {
            checkDevice();
            if (released) throw new IllegalStateException("Closed fragment instance");
        }

        public PreparedFragments prepared() { check(); return prepared; }

        /**
         * Install a completed worker-side cut against the current GPU pose. The previous instance
         * closes only after the transfer dispatch succeeds. Both meshes must fit the device budget.
         */
        public Instance replace(SolidFracture.MovingCut cut) {
            check();
            if (cut.source() != prepared) throw new IllegalArgumentException("Cut belongs to a different topology");
            Instance next = install(cut.replacement(), settings, obstacles, contacts);
            try {
                var layout = next.controlBytes;
                layout.clear().putFloat(cut.index()).putFloat(cut.childCount()).putFloat(0).putFloat(0);
                device.createCommandEncoder().writeToBuffer(next.controls, layout.flip());
                var remap = ComputeBindings.builder()
                        .storage("OldBodies", bodies, ComputeAccess.READ_ONLY)
                        .storage("NewBodies", next.bodies, ComputeAccess.READ_ONLY)
                        .storage("Previous", states[current], ComputeAccess.READ_ONLY)
                        .storage("Mapping", next.controls, ComputeAccess.READ_ONLY)
                        .storage("Next", next.states[0], ComputeAccess.WRITE_ONLY).build();
                inherit.dispatch(remap, next.count, 1, 1);
                next.age = age;
            } catch (RuntimeException | Error e) {
                next.close();
                throw e;
            }
            close();
            return next;
        }

        /**
         * Advance up to 1/30 s. Forests use up to four internal steps to limit constraint drift.
         * The impulse is applied only once. False means lifetime ended and the instance was released.
         */
        public boolean advance(float seconds, Kick kick) {
            check();
            Objects.requireNonNull(kick);
            int steps = substeps(seconds, constraints[current] != null);
            if (age + seconds >= settings.lifetime) {
                close();
                return false;
            }
            float dt = seconds / steps;
            update(dt, kick, -1);
            for (int n = 1; n < steps; n++) update(dt, Kick.NONE, -1);
            age += seconds;
            return true;
        }

        /** Pull a fraction of remaining displacement/rotation back to rest. One resets the exact bind pose. */
        public void reassemble(float fraction) {
            check();
            if (!(fraction > 0 && fraction <= 1)) throw new IllegalArgumentException("Expected fraction in (0,1]");
            update(0, Kick.NONE, fraction);
        }

        private void update(float dt, Kick kick, float assembly) {
            if (lastDt != dt || lastAssembly != assembly || !lastKick.equals(kick)) {
                controlBytes.clear();
                controlBytes.putFloat(dt).putFloat(settings.gravity).putFloat(settings.floorY).putFloat(settings.restitution);
                controlBytes.putFloat(settings.friction).putFloat(settings.drag)
                        .putFloat(settings.breakImpulse).putFloat(assembly);
                PreparedFragments.vec(controlBytes, kick.point, kick.radius);
                PreparedFragments.vec(controlBytes, kick.impulse, kick.radial);
                device.createCommandEncoder().writeToBuffer(controls, controlBytes.flip());
                lastKick = kick;
                lastDt = dt;
                lastAssembly = assembly;
            }
            motion.dispatch(updates[current], count, 1, 1);
            current = 1 - current;
            if (assembly < 0 && constraints[current] != null) {
                bonds.dispatch(constraints[current], count, 1, 1);
                current = 1 - current;
            }
            dirty = true;
        }

        /** Borrowed vec4s: position/sleep, quaternion XYZW, velocity/broken-bond, spin/transmitted impulse. */
        public LumenGpuBufferSlice poses() { check(); return states[current]; }

        /** Dispatch only once after the last substep. Call before opening any render pass. */
        public Draw prepareDraw() {
            check();
            if (dirty) {
                transform.dispatch(transforms[current], draw.vertexCount(), 1, 1);
                dirty = false;
            }
            return draw;
        }

        private void releaseBuffers() {
            var held = buffers.toArray(LumenGpuBuffer[]::new);
            long bytes = 0;
            for (var buffer : held) bytes += buffer.size();
            final long retiring = bytes;
            pending += retiring;
            LumenGpu.queueFencedTask(() -> {
                for (var buffer : held) buffer.close();
                pending -= retiring;
            });
            buffers.clear();
        }

        @Override public void close() {
            if (released) return;
            checkDevice();
            releaseBuffers();
            released = true;
            instances.remove(this);
            reserved -= size;
        }
    }

    @Override public void close() {
        if (closed) return;
        checkDevice();
        while (!instances.isEmpty()) instances.iterator().next().close();
        LumenGpu.queueFencedTask(this::releaseKernels);
        closed = true;
    }
}
