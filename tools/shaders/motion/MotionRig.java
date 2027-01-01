package com.kltyton.lumenfx.examples.motion;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import com.kltyton.lumenfx.api.client.attachment.MovingReferenceFrame;
import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry;
import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.SocketTransform;
import java.util.Objects;
import java.util.SplittableRandom;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.Vec3;
import net.minecraft.world.phys.shapes.VoxelShape;
import org.joml.Quaternionf;

/** Client-side examples. Own a separate binding per sword, wheel, bolt or engine. */
public final class MotionRig {
    private MotionRig() {}

    @FunctionalInterface
    public interface Spawn {
        EffectHandle create(String name, Vec3 position, long seed);
    }

    public static Spawn in(ClientLevel level) {
        Objects.requireNonNull(level);
        return (name, position, seed) -> VfxEffects.spawn(level,
                Identifier.fromNamespaceAndPath("lfx_motion", name), position, seed);
    }

    /** One handle per live source. Release stops emission and lets the previous particles decay. */
    private static final class Source {
        private final Spawn spawn;
        private final long seed;
        private EffectHandle handle;
        private String active;

        Source(Spawn spawn, long seed) {
            this.spawn = Objects.requireNonNull(spawn);
            this.seed = seed;
        }

        EffectHandle get(String name, Vec3 position) {
            if (!name.equals(active) || !handle.isAlive() || handle.stopping()) {
                release();
                handle = spawn.create(name, position, seed);
                active = name;
            }
            return handle;
        }

        void release() {
            if (handle != null) handle.close();
            handle = null;
            active = null;
        }
    }

    public static final class Blade implements AutoCloseable {
        private final Source source;
        private final Vec3 root;
        private final Vec3 tip;
        private final float pivot;

        /** The pivot is expressed in visible blade lengths from root towards tip. */
        public Blade(Spawn spawn, long seed, Vec3 root, Vec3 tip, float pivot) {
            if (!(root.distanceToSqr(tip) > 1e-10) || !Float.isFinite(pivot))
                throw new IllegalArgumentException("Invalid blade geometry");
            source = new Source(spawn, seed);
            this.root = root;
            this.tip = tip;
            this.pivot = pivot;
        }

        public boolean sample(Entity wielder, String socket, float partialTick) {
            return sample(VfxBoneSocketRegistry.sample(wielder, socket, partialTick));
        }

        /** Call after animation evaluation. A missing socket breaks the sweep. */
        public boolean sample(SocketTransform socket) {
            if (socket == null) {
                close();
                return false;
            }
            var q = socket.worldRotation();
            var pose = new EffectHandle.Pose(socket.worldPosition(), q.x, q.y, q.z, q.w,
                    socket.scaleX(), socket.scaleY(), socket.scaleZ());
            var a = pose.transformPosition(root);
            var b = pose.transformPosition(tip);
            if (a.distanceToSqr(b) < 1e-10) {
                close();
                return false;
            }
            var blade = source.get("blade", a);
            if (!blade.input().hasBladeSegment()) blade.setParameter("LumenFX.Ribbon.Pivot", pivot);
            blade.setBladeSegment(a, b);
            return true;
        }

        @Override public void close() { source.release(); }
    }

    /** Each adjacent pair shares one perturbed endpoint. Reuse these handles throughout a strike. */
    public static final class Arc implements AutoCloseable {
        private final Source[] segments;
        private final double[] phase;

        public Arc(Spawn spawn, long seed, int count) {
            if (count < 2 || count > 32) throw new IllegalArgumentException("Expected 2..32 segments");
            segments = new Source[count];
            phase = new double[count];
            var random = new SplittableRandom(seed);
            for (int i = 0; i < count; i++) {
                segments[i] = new Source(spawn, random.nextLong());
                phase[i] = random.nextDouble(2 * Math.PI);
            }
        }

        public void update(Vec3 start, Vec3 end, double seconds, double spread) {
            if (!Double.isFinite(seconds) || !Double.isFinite(spread) || spread < 0)
                throw new IllegalArgumentException("Invalid arc parameters");
            Vec3 axis = end.subtract(start);
            if (axis.lengthSqr() < 1e-8) {
                close();
                return;
            }
            Vec3 along = axis.normalize();
            Vec3 side = along.cross(Math.abs(along.y) > .92 ? new Vec3(1, 0, 0) : new Vec3(0, 1, 0)).normalize();
            Vec3 up = side.cross(along);
            Vec3 a = start;
            for (int i = 0; i < segments.length; i++) {
                double u = (i + 1.0) / segments.length;
                double radius = Math.sin(u * Math.PI) * Math.min(spread, .25 * axis.length());
                Vec3 b = i + 1 == segments.length ? end : start.lerp(end, u)
                        .add(side.scale(radius * Math.sin(phase[i] + 43 * seconds)))
                        .add(up.scale(radius * Math.cos(1.73 * phase[i] + 31 * seconds)));
                EffectHandle beam = segments[i].get("arc", a);
                beam.moveTo(a);
                beam.setBeamEnd(b);
                a = b;
            }
        }

        @Override public void close() {
            for (var segment : segments) segment.release();
        }
    }

    public enum Contact { AIR, GROUND, WATER }

    /** Probe up to 4 cm below a tyre's lowest point, including stairs and waterlogged blocks. */
    public static Contact contact(ClientLevel level, Vec3 bottom) {
        var pos = BlockPos.containing(bottom.add(0, -.04, 0));
        var chunk = level.getChunkSource().getChunk(pos.getX() >> 4, pos.getZ() >> 4, ChunkStatus.FULL, false);
        if (chunk == null) return Contact.AIR;
        boolean supported = false;
        for (int i = 0; i < 2 && pos.getY() <= bottom.y + .04; i++, pos = pos.above()) {
            var state = chunk.getBlockState(pos);
            var fluid = state.getFluidState();
            var sample = contact(bottom, pos, state.getCollisionShape(level, pos),
                    fluid.is(FluidTags.WATER) ? fluid.getHeight(level, pos) : 0);
            if (sample == Contact.WATER) return sample;
            supported |= sample == Contact.GROUND;
        }
        return supported ? Contact.GROUND : Contact.AIR;
    }

    /** Same query for vehicle engines that already own a collision snapshot. */
    public static Contact contact(Vec3 bottom, BlockPos pos, VoxelShape shape, double waterHeight) {
        var lower = bottom.add(0, -.04, 0);
        var hit = shape.clip(bottom.add(0, .04, 0), lower, pos);
        double surface = pos.getY() + waterHeight;
        if (waterHeight > 0 && surface >= lower.y && (hit == null || surface > hit.getLocation().y + .001))
            return Contact.WATER;
        return hit == null ? Contact.AIR : Contact.GROUND;
    }

    public static final class Wheel implements AutoCloseable {
        private final Source source;

        public Wheel(Spawn spawn, long seed) { source = new Source(spawn, seed); }

        /** Velocity in blocks per second. A vehicle physics contact can bypass the block probe. */
        public void update(Vec3 bottom, Vec3 velocity, Contact contact) {
            Objects.requireNonNull(contact);
            double speed = Math.hypot(velocity.x, velocity.z);
            if (contact == Contact.AIR || speed < .22) {
                close();
                return;
            }
            String id = contact == Contact.WATER ? "splash" : "dust";
            var q = new Quaternionf().rotationY((float)Math.atan2(-velocity.x, -velocity.z));
            var handle = source.get(id, bottom);
            handle.setPose(new EffectHandle.Pose(bottom, q.x, q.y, q.z, q.w, 1));
            handle.setColor(1, 1, 1, (float)Math.min(1, .22 + speed * .18));
        }

        @Override public void close() { source.release(); }
    }

    public static final class Jet implements AutoCloseable {
        private final Source flame;
        private final Source heat;

        public Jet(Spawn spawn, long seed) {
            flame = new Source(spawn, seed);
            heat = new Source(spawn, seed ^ 0x5935ca1L);
        }

        /** The nozzle emits towards its local +Z axis. Zero refraction skips the scene-copy emitter. */
        public void update(MovingReferenceFrame frame, Vec3 offset, Quaternionf nozzle,
                           float throttle, float refractionPixels) {
            if (!Float.isFinite(throttle) || throttle < 0 || throttle > 1
                    || !Float.isFinite(refractionPixels) || refractionPixels < 0 || refractionPixels > 16)
                throw new IllegalArgumentException("Expected throttle in [0,1] and refraction in [0,16] px");
            if (throttle == 0) {
                close();
                return;
            }
            var pose = frame.transformLocalPose(offset, nozzle, .45f + .55f * throttle);
            var core = flame.get("jet", pose.position());
            core.setPose(pose);
            core.setColor(1, 1, 1, throttle);
            if (refractionPixels == 0) {
                heat.release();
                return;
            }
            var air = heat.get("heat", pose.position());
            air.setPose(pose);
            air.setMaterialParameters("air", refractionPixels * throttle, 2.8f, 5.7f, 1);
        }

        @Override public void close() {
            flame.release();
            heat.release();
        }
    }
}
