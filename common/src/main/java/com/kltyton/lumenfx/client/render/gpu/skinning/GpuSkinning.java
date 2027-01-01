package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * GPU linear blend skinning for LFSK meshes. One session shares its kernels across all instances.
 * Except for precompile(), call on the render thread outside a render pass. Close before the current
 * device is destroyed or replaced. Output is borrowed, never read back by this implementation.
 */
public final class GpuSkinning implements AutoCloseable {
    private final LumenGpuDevice device;
    private final ComputeRuntime runtime;
    private final ComputeKernel palette;
    private final ComputeKernel deform;
    private @Nullable ComputeKernel morphBlend;
    private @Nullable ComputeKernel morphNormals;
    private @Nullable ComputeKernel tangentDeform;
    private @Nullable ComputeKernel placedPalette;
    private @Nullable ComputeKernel batchDeform;
    private @Nullable ComputeKernel tangentBatchDeform;
    private @Nullable ComputeKernel batchIndices;
    private @Nullable ComputeKernel areaLocal;
    private @Nullable ComputeKernel areaNormalize;
    private @Nullable ComputeKernel attach;
    private @Nullable ComputeKernel positions;
    private @Nullable ComputeKernel swept;
    private final Set<Instance> instances = new HashSet<>();
    private final IdentityHashMap<GltfMorphAsset, ShapeData> sharedShapes = new IdentityHashMap<>();
    private boolean closed;

    /** Optional worker-thread shader preparation. Does not allocate device resources. */
    public static void precompile() { SkinKernels.compile(); }

    /** Also prepare the optional shape-key kernels on a worker. */
    public static void precompileMorph() {
        precompile();
        MorphKernels.compile();
        SkinKernels.tangent();
    }

    public static void precompilePlacement() { SkinKernels.placed(); }
    public static void precompileBatch(boolean tangents) {
        SkinKernels.batchIndices();
        SkinKernels.batch(tangents);
    }
    public static void precompileDynamicArea() { AreaKernels.compile(); }

    public static boolean supported() {
        LumenGpu.assertOnRenderThread();
        return ComputeRuntime.supportsStorageBufferKernels(LumenGpu.getDevice());
    }

    public static GpuSkinning open() {
        if (!supported()) throw new UnsupportedOperationException("LFSK requires storage-buffer compute support");
        return new GpuSkinning(LumenGpu.getDevice(), SkinKernels.compile());
    }

    private GpuSkinning(LumenGpuDevice device, SkinKernels.Programs programs) {
        this.device = device;
        runtime = ComputeRuntime.create(device);
        try {
            palette = runtime.createKernel(programs.palette());
            try {
                deform = runtime.createKernel(programs.deform());
            } catch (RuntimeException | Error failure) {
                palette.close();
                throw failure;
            }
        } catch (RuntimeException | Error failure) {
            runtime.close();
            throw failure;
        }
    }

    private void checkDevice() {
        LumenGpu.assertOnRenderThread();
        if (closed || device != LumenGpu.getDevice()) throw new IllegalStateException("Inactive skinning device");
    }

    public Instance upload(GltfSkinAsset asset) {
        return upload(asset, List.of());
    }

    /** Barycentric attachment on the indexed, deformed triangle. Weight c = 1 - a - b. */
    public record Anchor(int triangle, float a, float b) {
        public Anchor {
            if (triangle < 0 || !(a >= 0 && b >= 0 && a + b <= 1)) {
                throw new IllegalArgumentException("Invalid LFSK attachment");
            }
        }
    }

    /** Optional persistent point attachments for emitters, trails and other GPU consumers. */
    public Instance upload(GltfSkinAsset asset, List<Anchor> anchors) {
        return upload(asset, anchors, null, null);
    }

    /**
     * Live, immutable shape buffers in this session. Logical byte counts exclude driver padding,
     * pending fenced destruction, and all per-instance storage, including mutable target weights.
     */
    public record MorphStorage(int clips, int instances, long sharedBytes, long avoidedBytes) {}

    public MorphStorage morphStorage() {
        checkDevice();
        int users = 0;
        long bytes = 0, avoided = 0;
        for (ShapeData data : sharedShapes.values()) {
            long size = data.planes.length() + (data.fans == null ? 0L : data.fans.length());
            bytes += size;
            avoided += size * (data.users - 1);
            users += data.users;
        }
        return new MorphStorage(sharedShapes.size(), users, bytes, avoided);
    }

    private LumenGpuBufferSlice uploadTo(ArrayDeque<LumenGpuBuffer> owner, String label, ByteBuffer data, int flags) {
        if (data.remaining() > runtime.maxStorageBufferBytes()) throw new IllegalArgumentException(label + " exceeds SSBO limit");
        var buffer = device.createBuffer(() -> "LFSK " + label,
                ComputeUsage.storageBuffer(flags | LumenGpuBuffer.USAGE_COPY_DST), data);
        owner.addFirst(buffer);
        return buffer.slice();
    }

    private static void retire(ArrayDeque<LumenGpuBuffer> buffers) {
        if (buffers.isEmpty()) return;
        var pending = buffers.toArray(LumenGpuBuffer[]::new);
        LumenGpu.queueFencedTask(() -> {
            for (var buffer : pending) buffer.close();
        });
        buffers.clear();
    }

    // The asset object is immutable. A resource reload produces a different key even for the same path.
    private final class ShapeData {
        final GltfMorphAsset clip;
        final ArrayDeque<LumenGpuBuffer> buffers = new ArrayDeque<>();
        final LumenGpuBufferSlice planes;
        final @Nullable LumenGpuBufferSlice fans;
        int users;

        ShapeData(GltfMorphAsset clip) {
            this.clip = clip;
            try {
                planes = uploadTo(buffers, "Planes", clip.planes(), 0);
                var adjacency = clip.neighbors();
                fans = adjacency == null ? null : uploadTo(buffers, "Fans", adjacency, 0);
            } catch (RuntimeException | Error failure) {
                retire(buffers);
                throw failure;
            }
        }
    }

    /** Start with sample zero. Subsequent weights may come from the clip or the host. */
    public Instance uploadMorphed(GltfMorphAsset morph, List<Anchor> anchors) {
        return upload(morph.skin(), anchors, morph, null);
    }

    /**
     * One independent deformation for a visible placement. Supply the original, uncomposed
     * joint worlds to update(). The GPU applies the immutable local transform before skinning.
     */
    public Instance uploadPlaced(GltfInstanceAsset batch, int index, @Nullable GltfMorphAsset morph,
                                 List<Anchor> anchors) {
        return uploadBatch(batch, index, 1, morph, anchors);
    }

    /**
     * Deform a contiguous placement range using a single joint palette, one set of morph weights
     * and one vertex dispatch. Outputs and anchor triangle numbers are in copy-major order.
     * Split groups by animation clock, material or visibility as needed.
     */
    public Instance uploadBatch(GltfInstanceAsset batch, int first, int count, @Nullable GltfMorphAsset morph,
                                List<Anchor> anchors) {
        if (morph != null && morph.skin() != batch.skin())
            throw new IllegalArgumentException("Load placement and morph against the same skin object");
        return upload(batch.skin(), anchors, morph, batch.transforms(first, count));
    }

    private Instance upload(GltfSkinAsset asset, List<Anchor> anchors, @Nullable GltfMorphAsset morph,
                            @Nullable ByteBuffer placement) {
        checkDevice();
        int copies = placement == null ? 1 : placement.remaining() / 64;
        if ((long) copies * asset.vertexCount() > 500_000 || (long) copies * asset.indexCount() > 3_000_000)
            throw new IllegalArgumentException("Split the placement group to fit the LFSK geometry budget");
        if (anchors.size() > 500_000) throw new IllegalArgumentException("Too many LFSK attachments");
        if (!anchors.isEmpty() && attach == null) attach = runtime.createKernel(SkinKernels.compile().attach());
        if (copies > 1) {
            if (batchIndices == null) batchIndices = runtime.createKernel(SkinKernels.batchIndices());
            if (morph != null && morph.hasTangents()) {
                if (tangentBatchDeform == null) tangentBatchDeform = runtime.createKernel(SkinKernels.batch(true));
            } else if (batchDeform == null) batchDeform = runtime.createKernel(SkinKernels.batch(false));
        } else if (placement != null && placedPalette == null) {
            placedPalette = runtime.createKernel(SkinKernels.placed());
        }
        if (morph != null) {
            var programs = MorphKernels.compile();
            if (morphBlend == null) morphBlend = runtime.createKernel(programs.blend());
            if (morph.neighbors() != null && morphNormals == null)
                morphNormals = runtime.createKernel(programs.normals());
            if (copies == 1 && morph.hasTangents() && tangentDeform == null)
                tangentDeform = runtime.createKernel(SkinKernels.tangent());
        }
        Instance instance = new Instance(asset, List.copyOf(anchors), morph, placement);
        instances.add(instance);
        return instance;
    }

    /**
     * Interleaved world-space vec4 position (w=1), vec4 normal (w=0), 32 bytes per vertex.
     * Triangle indices are unsigned 32-bit. Both slices are valid SSBOs and vertex/index inputs.
     * Do not close their buffers. Consume before updating or closing the owning instance.
     */
    public record Surface(LumenGpuBufferSlice vertices, LumenGpuBufferSlice indices, int vertexCount, int indexCount) {}

    public final class Instance implements AutoCloseable {
        private final ArrayDeque<LumenGpuBuffer> buffers = new ArrayDeque<>();
        private final int joints;
        private final int copies;
        private final int sourceVertices;
        private final @Nullable MorphState morph;
        private @Nullable ShapeData shared;
        private final Object topology;
        private final LumenGpuBufferSlice worlds;
        private final LumenGpuBufferSlice inverse;
        private final LumenGpuBufferSlice matrices;
        private final @Nullable LumenGpuBufferSlice placement;
        private final @Nullable LumenGpuBufferSlice tangents;
        private @Nullable LumenGpuBufferSlice areaSums;
        private boolean dynamicArea;
        private final ComputeBindings poseBindings;
        private final ComputeBindings vertexBindings;
        private final Surface surface;
        private final int pointCount;
        private final @Nullable ComputeBindings pointBindings;
        private final @Nullable LumenGpuBufferSlice points;
        private final ByteBuffer staging;
        private boolean released;
        private boolean dirty = true;

        private Instance(GltfSkinAsset asset, List<Anchor> anchors, @Nullable GltfMorphAsset shapes,
                         @Nullable ByteBuffer local) {
            topology = asset.topology;
            joints = asset.jointCount();
            copies = local == null ? 1 : local.remaining() / 64;
            sourceVertices = asset.vertexCount();
            int totalVertices = copies * sourceVertices;
            int totalIndices = copies * asset.indexCount();
            pointCount = anchors.size();
            int largest = Math.max(pointCount, Math.max(joints, totalVertices));
            if (copies > 1) largest = Math.max(largest, totalIndices);
            if ((largest + SkinKernels.GROUP - 1) / SkinKernels.GROUP > runtime.maxWorkGroups(0)) {
                throw new IllegalArgumentException("LFSK dispatch exceeds device workgroup count");
            }
            staging = ByteBuffer.allocateDirect(joints * 64).order(ByteOrder.LITTLE_ENDIAN);
            try {
                worlds = uploadData("Worlds", asset.initialPose(), 0);
                inverse = uploadData("InverseBinds", asset.inverseBindMatrices(), 0);
                placement = local == null ? null : uploadData("Placement", local, 0);
                matrices = allocate("Palette", joints * 64, 0);
                var vertices = uploadData("BindVertices", asset.bindVertices(), 0);
                if (shapes == null) {
                    morph = null;
                } else {
                    shared = sharedShapes.computeIfAbsent(shapes, ShapeData::new);
                    shared.users++;
                    morph = new MorphState(shared, vertices);
                }
                var influences = uploadData("Influences", asset.jointWeights(), 0);
                var indices = uploadData("Triangles", asset.triangleIndices(), LumenGpuBuffer.USAGE_INDEX);
                if (copies > 1) {
                    var expanded = allocate("Expanded", totalIndices * 4,
                            LumenGpuBuffer.USAGE_INDEX | LumenGpuBuffer.USAGE_COPY_SRC);
                    var expand = ComputeBindings.builder()
                            .storage("BindVertices", vertices, ComputeAccess.READ_ONLY)
                            .storage("Triangles", indices, ComputeAccess.READ_ONLY)
                            .storage("Expanded", expanded, ComputeAccess.WRITE_ONLY).build();
                    batchIndices.dispatch(expand, totalIndices, 1, 1);
                    indices = expanded;
                }
                var output = allocate("Surface", totalVertices * 32,
                        LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_COPY_SRC);
                surface = new Surface(output, indices, totalVertices, totalIndices);
                poseBindings = bindPose(worlds);
                var bindings = ComputeBindings.builder()
                        .storage("BindVertices", vertices, ComputeAccess.READ_ONLY)
                        .storage("Influences", influences, ComputeAccess.READ_ONLY)
                        .storage("Palette", matrices, ComputeAccess.READ_ONLY)
                        .storage("Surface", output, ComputeAccess.WRITE_ONLY);
                if (morph != null && shared != null && morph.clip.hasTangents()) {
                    tangents = allocate("Tangents", totalVertices * 16,
                            LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_COPY_SRC);
                    bindings.storage("Planes", shared.planes, ComputeAccess.READ_ONLY)
                            .storage("Weights", morph.weights, ComputeAccess.READ_ONLY)
                            .storage("Tangents", tangents, ComputeAccess.WRITE_ONLY);
                } else {
                    tangents = null;
                }
                if (copies > 1) bindings.storage("Placements", placement, ComputeAccess.READ_ONLY);
                vertexBindings = bindings.build();
                if (pointCount > 0) {
                    var data = ByteBuffer.allocateDirect(16 * pointCount).order(ByteOrder.LITTLE_ENDIAN);
                    for (Anchor anchor : anchors) {
                        if (anchor.triangle() >= totalIndices / 3) {
                            throw new IllegalArgumentException("Unknown LFSK attachment triangle");
                        }
                        data.putInt(anchor.triangle()).putFloat(anchor.a()).putFloat(anchor.b())
                                .putFloat(1f - (anchor.a() + anchor.b()));
                    }
                    var locations = uploadData("Anchors", data.flip(), 0);
                    points = allocate("Points", pointCount * 32,
                            LumenGpuBuffer.USAGE_VERTEX | LumenGpuBuffer.USAGE_COPY_SRC);
                    pointBindings = ComputeBindings.builder()
                            .storage("Surface", output, ComputeAccess.READ_ONLY)
                            .storage("Triangles", indices, ComputeAccess.READ_ONLY)
                            .storage("Anchors", locations, ComputeAccess.READ_ONLY)
                            .storage("Points", points, ComputeAccess.WRITE_ONLY).build();
                } else {
                    pointBindings = null;
                    points = null;
                }
            } catch (RuntimeException | Error failure) {
                releaseBuffers();
                throw failure;
            }
        }

        private final class MorphState {
            final GltfMorphAsset clip;
            final LumenGpuBufferSlice weights;
            final ByteBuffer values;
            final ComputeBindings blend;
            final @Nullable ComputeBindings normals;
            boolean pending = true;

            MorphState(ShapeData data, LumenGpuBufferSlice vertices) {
                clip = data.clip;
                values = ByteBuffer.allocateDirect(4 * clip.targetCount()).order(ByteOrder.LITTLE_ENDIAN);
                weights = allocate("Weights", values.capacity(), LumenGpuBuffer.USAGE_COPY_DST);
                blend = ComputeBindings.builder()
                        .storage("Planes", data.planes, ComputeAccess.READ_ONLY)
                        .storage("Weights", weights, ComputeAccess.READ_ONLY)
                        .storage("BindVertices", vertices, ComputeAccess.READ_WRITE).build();
                var fans = data.fans;
                normals = fans == null ? null : ComputeBindings.builder()
                        .storage("Fans", fans, ComputeAccess.READ_ONLY)
                        .storage("BindVertices", vertices, ComputeAccess.READ_WRITE).build();
                set(clip.sample(0));
            }

            void set(float[] next) {
                if (next.length != clip.targetCount()) throw new IllegalArgumentException("Wrong LFM1 weight count");
                boolean changed = false;
                for (int i = 0; i < next.length; i++) {
                    if (!(Math.abs(next[i]) <= 1e6f)) throw new IllegalArgumentException("Invalid LFM1 weight " + i);
                    changed |= next[i] != values.getFloat(4 * i);
                }
                if (changed) {
                    for (int i = 0; i < next.length; i++) values.putFloat(4 * i, next[i]);
                    pending = true;
                }
            }

            void apply() {
                if (!pending) return;
                device.createCommandEncoder().writeToBuffer(weights, values.rewind());
                morphBlend.dispatch(blend, sourceVertices, 1, 1);
                if (normals != null) morphNormals.dispatch(normals, sourceVertices, 1, 1);
                pending = false;
            }
        }

        /** Schedule absolute target weights. The next surface access or joint update applies the change. */
        public void setMorphWeights(float[] weights) {
            check();
            if (morph == null) throw new IllegalStateException("No LFM1 companion");
            morph.set(weights);
        }

        /** Clamp and step at the companion's sample times, matching the LFP1 host. */
        public void sampleMorph(double seconds) {
            check();
            if (morph == null) throw new IllegalStateException("No LFM1 companion");
            morph.set(morph.clip.sample(seconds));
        }

        private ComputeBindings bindPose(LumenGpuBufferSlice pose) {
            var bindings = ComputeBindings.builder()
                    .storage("Worlds", pose, ComputeAccess.READ_ONLY)
                    .storage("InverseBinds", inverse, ComputeAccess.READ_ONLY)
                    .storage("Palette", matrices, ComputeAccess.WRITE_ONLY);
            if (placement != null && copies == 1) bindings.storage("Placement", placement, ComputeAccess.READ_ONLY);
            return bindings.build();
        }

        private LumenGpuBufferSlice uploadData(String label, ByteBuffer data, int flags) {
            return uploadTo(buffers, label, data, flags);
        }

        private LumenGpuBufferSlice allocate(String label, int bytes, int flags) {
            if (bytes > runtime.maxStorageBufferBytes()) throw new IllegalArgumentException(label + " exceeds SSBO limit");
            var buffer = device.createBuffer(() -> "LFSK " + label, ComputeUsage.storageBuffer(flags), bytes);
            buffers.addFirst(buffer);
            return buffer.slice();
        }

        private void check() {
            checkDevice();
            if (released) throw new IllegalStateException("Closed LFSK instance");
        }

        /** Returns the latest output. The first call evaluates the exported demonstration pose. */
        public Surface surface() {
            check();
            if (dirty) evaluate(poseBindings);
            else if (morph != null && morph.pending) deformSurface();
            return surface;
        }

        public int triangleCount() { return surface.indexCount() / 3; }
        public int placementCount() { return copies; }

        /** Borrowed LFM2 vec4 stream. XYZ is orthogonal to the surface normal, W is bitangent sign. */
        public LumenGpuBufferSlice tangents() {
            if (tangents == null) throw new IllegalStateException("No LFM2 tangent stream");
            surface();
            return tangents;
        }

        /**
         * Opt in to sampling by current triangle area. Keep disabled for stable triangle
         * assignments during stretching. Updated when a ParticleSurface uploads its stream.
         */
        public void setDynamicAreaSampling(boolean enabled) {
            check();
            if (enabled && areaSums == null) {
                if (triangleCount() > 16_384) throw new IllegalArgumentException("Particle surface exceeds 16384 faces");
                var programs = AreaKernels.compile();
                if (areaLocal == null) areaLocal = runtime.createKernel(programs.local());
                if (areaNormalize == null) areaNormalize = runtime.createKernel(programs.normalize());
                areaSums = allocate("PageSums", 4 * (1 + (triangleCount() + 63) / 64), 0);
            }
            dynamicArea = enabled;
        }

        /**
         * Populate XYZ and optionally the sampling CDF in the final triangle records.
         * UVs, colors, texture data and the original CPU snapshot remain unchanged.
         */
        public void writeParticlePositions(LumenGpuBufferSlice prefix) {
            LumenGpu.assertOnRenderThread();
            if (released || closed || device != LumenGpu.getDevice()) return;
            if (prefix.length() < 16L + triangleCount() * 112L || prefix.length() % 16 != 0
                    || prefix.offset() != 0 || prefix.buffer().isClosed() || buffers.contains(prefix.buffer())
                    || (prefix.buffer().usage() & ComputeUsage.STORAGE_BUFFER) == 0
                    || prefix.length() > runtime.maxStorageBufferBytes()
                    || (surface.indexCount() + SkinKernels.GROUP - 1) / SkinKernels.GROUP > runtime.maxWorkGroups(0)) {
                throw new IllegalArgumentException("Invalid GPU particle surface destination or dispatch size");
            }
            var current = surface();
            if (dynamicArea) {
                var local = ComputeBindings.builder()
                        .storage("Surface", current.vertices(), ComputeAccess.READ_ONLY)
                        .storage("Triangles", current.indices(), ComputeAccess.READ_ONLY)
                        .storage("Parameters", prefix, ComputeAccess.WRITE_ONLY)
                        .storage("PageSums", areaSums, ComputeAccess.WRITE_ONLY).build();
                var normalize = ComputeBindings.builder()
                        .storage("PageSums", areaSums, ComputeAccess.READ_ONLY)
                        .storage("Parameters", prefix, ComputeAccess.READ_WRITE).build();
                areaLocal.dispatch(local, triangleCount(), 1, 1);
                areaNormalize.dispatch(normalize, triangleCount(), 1, 1);
                return;
            }
            if (positions == null) positions = runtime.createKernel(SkinKernels.compile().positions());
            var bindings = ComputeBindings.builder()
                    .storage("Surface", current.vertices(), ComputeAccess.READ_ONLY)
                    .storage("Triangles", current.indices(), ComputeAccess.READ_ONLY)
                    .storage("Parameters", prefix, ComputeAccess.WRITE_ONLY).build();
            positions.dispatch(bindings, current.indexCount(), 1, 1);
        }

        public boolean sharesTopology(Instance other) {
            return topology == other.topology && copies == other.copies;
        }

        /** Two layers of conservative bounds. Each workgroup builds one 64-triangle page. */
        public int collisionFloats() {
            int faces = triangleCount();
            return faces * 32 + ((faces + 63) / 64) * 8;
        }

        /** Returns zero if the host released either pose. The destination must end at the last node. */
        public int writeSweptNodes(Instance previous, LumenGpuBufferSlice prefix) {
            LumenGpu.assertOnRenderThread();
            if (!sharesTopology(previous)) throw new IllegalArgumentException("Different LFSK topology");
            if (closed || released || device != LumenGpu.getDevice() || !previous.available()) return 0;
            if (prefix.offset() != 0 || prefix.length() % 16 != 0 || prefix.length() < collisionFloats() * 4L
                    || prefix.length() > runtime.maxStorageBufferBytes() || prefix.buffer().isClosed()
                    || buffers.contains(prefix.buffer()) || previous.buffers.contains(prefix.buffer())
                    || (prefix.buffer().usage() & ComputeUsage.STORAGE_BUFFER) == 0
                    || (triangleCount() + 63) / 64 > runtime.maxWorkGroups(0)) {
                throw new IllegalArgumentException("Invalid LFSK collider destination");
            }
            Surface current = surface();
            if (swept == null) swept = runtime.createKernel(SkinKernels.compile().swept());
            var bindings = ComputeBindings.builder()
                    .storage("OldPose", previous.surface().vertices(), ComputeAccess.READ_ONLY)
                    .storage("NewPose", current.vertices(), ComputeAccess.READ_ONLY)
                    .storage("Triangles", current.indices(), ComputeAccess.READ_ONLY)
                    .storage("Nodes", prefix, ComputeAccess.WRITE_ONLY).build();
            swept.dispatch(bindings, triangleCount(), 1, 1);
            return (triangleCount() + 63) / 64;
        }

        private boolean available() {
            return !released && !closed && device == LumenGpu.getDevice();
        }

        /** Borrowed position/normal pairs, same layout as surface vertices in supplied anchor order. */
        public LumenGpuBufferSlice attachments() {
            if (points == null) throw new IllegalStateException("No attachments on this LFSK instance");
            surface();
            return points;
        }

        /** Uploads just one column-major world matrix per joint in asset.jointNode order. */
        public Surface update(float[] jointWorldMatrices) {
            check();
            if (jointWorldMatrices.length != joints * 16) throw new IllegalArgumentException("Wrong LFSK matrix count");
            staging.clear();
            for (int i = 0; i < jointWorldMatrices.length; i++) {
                float value = jointWorldMatrices[i];
                if (!GltfSkinAsset.affineComponent(value, i)) throw new IllegalArgumentException("Invalid matrix at joint " + i / 16);
                staging.putFloat(value);
            }
            dirty = true;
            device.createCommandEncoder().writeToBuffer(worlds, staging.flip());
            return evaluate(poseBindings);
        }

        /** Direct GPU path. Caller supplies a valid, aligned, non-aliasing SSBO of jointCount mat4s. */
        public Surface update(LumenGpuBufferSlice jointWorldMatrices) {
            check();
            if (jointWorldMatrices.length() != joints * 64L || jointWorldMatrices.buffer().isClosed()
                    || (jointWorldMatrices.buffer().usage() & ComputeUsage.STORAGE_BUFFER) == 0
                    || jointWorldMatrices.offset() % runtime.storageBufferAlignment() != 0
                    || buffers.contains(jointWorldMatrices.buffer())) {
                throw new IllegalArgumentException("Expected an aligned external SSBO of LFSK matrices");
            }
            return evaluate(bindPose(jointWorldMatrices));
        }

        private Surface evaluate(ComputeBindings bindings) {
            dirty = true;
            (placement == null || copies > 1 ? palette : placedPalette).dispatch(bindings, joints, 1, 1);
            return deformSurface();
        }

        private Surface deformSurface() {
            // A morph-only change must reuse the most recent GPU palette, including external poses.
            dirty = true;
            if (morph != null) morph.apply();
            var kernel = copies > 1 ? (tangents == null ? batchDeform : tangentBatchDeform)
                                    : (tangents == null ? deform : tangentDeform);
            kernel.dispatch(vertexBindings, surface.vertexCount(), 1, 1);
            if (pointBindings != null) attach.dispatch(pointBindings, pointCount, 1, 1);
            dirty = false;
            return surface;
        }

        private void releaseBuffers() {
            if (shared != null) {
                if (--shared.users == 0) {
                    sharedShapes.remove(shared.clip);
                    buffers.addAll(shared.buffers);
                    shared.buffers.clear();
                }
                shared = null;
            }
            retire(buffers);
        }

        @Override public void close() {
            if (released) return;
            checkDevice();
            releaseBuffers();
            instances.remove(this);
            released = true;
        }
    }

    /** Also closes all live instances. Actual resource destruction is fenced by the host. */
    @Override public void close() {
        if (closed) return;
        checkDevice();
        while (!instances.isEmpty()) instances.iterator().next().close();
        LumenGpu.queueFencedTask(() -> {
            // Reverse order, null-safe, including partial optional-kernel initialization.
            try (runtime; palette; var bounds = swept; var xyz = positions; var anchors = attach;
                 deform; var normals = morphNormals; var blend = morphBlend; var placed = placedPalette;
                 var tangent = tangentDeform; var normalize = areaNormalize; var local = areaLocal;
                 var flat = batchDeform; var withTangents = tangentBatchDeform; var indices = batchIndices) {
                // The fence guarantees that kernels are no longer in flight.
            }
        });
        closed = true;
    }
}
