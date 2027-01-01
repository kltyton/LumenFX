package com.kltyton.lumenfx.client.compat.interop;

import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.field;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.method;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.type;

import com.kltyton.lumenfx.api.client.attachment.VfxBoneSocketRegistry.SocketTransform;
import com.kltyton.lumenfx.client.compat.interop.OptionalBinding.Access;
import com.kltyton.lumenfx.client.scene.physics.interop.MovingColliders;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.BreakSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ExternalForceSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.ImpactSample;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.PhysicsWorldProvider;
import com.kltyton.lumenfx.client.scene.physics.interop.PhysicsModInterop.RigidBodySample;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.WeakHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix3f;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.jspecify.annotations.Nullable;

/** One physics source per contraption, independently of whether Flywheel batches its draws. */
public final class CreateStructures implements PhysicsWorldProvider {
    private static final Vec3 X = new Vec3(1, 0, 0), Y = new Vec3(0, 1, 0), Z = new Vec3(0, 0, 1);
    private static final OptionalBinding<Api> CREATE = new OptionalBinding<>("create", Api::new);
    private static final int MAX_BOXES = 8192;
    private final Map<Entity, Cached> shapes = new WeakHashMap<>();

    private static final class Api {
        final Class<?> entity = type("com.simibubi.create.content.contraptions.AbstractContraptionEntity");
        final Class<?> structure = type("com.simibubi.create.content.contraptions.Contraption");
        final Access global = method(entity, "toGlobalVector", Vec3.class, float.class);
        final Access rotation = method(entity, "applyRotation", Vec3.class, float.class);
        final Access motion = method(entity, "getContactPointMotion", Vec3.class);
        final Access contraption = method(entity, "getContraption");
        final Access blocks = method(structure, "getBlocks");
        final Access colliders = method(structure, "getSimplifiedEntityColliders");
        final Packed packed = structure.getMethod("getSimplifiedEntityColliders").getReturnType() == Optional.class
                ? null : new Packed();

        Api() throws ReflectiveOperationException {}

        Vector3f axis(Entity owner, Vec3 v, float tick) {
            Vec3 axis = (Vec3) rotation.read(owner, v, tick);
            return new Vector3f((float) axis.x, (float) axis.y, (float) axis.z);
        }

        Quaternionf orientation(Entity owner, float tick) {
            return new Quaternionf().setFromNormalized(new Matrix3f(axis(owner, X, tick),
                    axis(owner, Y, tick), axis(owner, Z, tick))).normalize();
        }
    }

    private static final class Packed {
        final Class<?> list = type("com.simibubi.create.foundation.collision.CollisionList");
        final Access size = field(list, "size");
        final Access x = field(list, "centerX"), y = field(list, "centerY"), z = field(list, "centerZ");
        final Access a = field(list, "extentsX"), b = field(list, "extentsY"), c = field(list, "extentsZ");

        Packed() throws ReflectiveOperationException {}
    }

    private record Cached(List<AABB> boxes, MovingColliders.Shape shape) {}

    @Override public String id() { return "create"; }
    @Override public boolean isAvailable() { return CREATE.get() != null; }
    @Override public void onLevelUnload(ClientLevel level) { shapes.clear(); }

    /** Local coordinates in contraption block units, using the same interpolation as Create itself. */
    public static @Nullable SocketTransform at(Entity owner, Vec3 local, float tick) {
        Api api = CREATE.get();
        if (api == null || !api.entity.isInstance(owner) || !Minecraft.getInstance().isSameThread()
                || owner.isRemoved() || !Float.isFinite(tick) || !Double.isFinite(local.lengthSqr())) return null;
        try {
            if (api.contraption.read(owner) == null) return null;
            tick = Math.max(0, Math.min(1, tick));
            Vec3 position = (Vec3) api.global.read(owner, local, tick);
            return new SocketTransform(position, api.orientation(owner, tick), 1, 1, 1, owner.position());
        } catch (RuntimeException | LinkageError ex) {
            CREATE.failed(ex);
            return null;
        }
    }

    public static @Nullable SocketTransform socket(Entity owner, String key, float tick) {
        if (key.length() > 120) return null;
        String[] xyz = key.substring("create:".length()).split(",", 4);
        if (xyz.length != 3) return null;
        try {
            return at(owner, new Vec3(Double.parseDouble(xyz[0]), Double.parseDouble(xyz[1]),
                    Double.parseDouble(xyz[2])), tick);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    @Override
    public void collect(ClientLevel level, Vec3 focus, double radius, List<RigidBodySample> bodies,
            List<ImpactSample> impacts, List<BreakSample> breaks, List<ExternalForceSample> forces) {
        Api api = CREATE.get();
        if (api == null) return;
        try {
            AABB area = new AABB(focus, focus).inflate(radius);
            for (Entity entity : level.getEntitiesOfClass(Entity.class, area, api.entity::isInstance)) {
                if (entity.isRemoved()) continue;
                Object structure = api.contraption.read(entity);
                if (structure == null) continue;
                AABB bounds = entity.getBoundingBox();
                Vec3 center = bounds.getCenter();
                Vec3 velocity = ((Vec3) api.motion.read(entity, center)).scale(20);
                Quaternionf current = api.orientation(entity, 1);
                Vec3 angular = angularVelocity(api.orientation(entity, 0), current);
                MovingColliders.Shape shape = shape(entity, api.colliders.read(structure), api.packed);
                MovingColliders local = shape == null ? null : new MovingColliders(shape,
                        (Vec3) api.global.read(entity, Vec3.ZERO, 1f), current);
                int count = ((Map<?, ?>) api.blocks.read(structure)).size();
                bodies.add(new RigidBodySample("create:" + entity.getUUID(), center, velocity, angular,
                        Math.max(1, count) * 100f, bounds, true, "create:contraption", local));
            }
        } catch (RuntimeException | LinkageError ex) {
            CREATE.failed(ex);
        }
    }

    static Vec3 angularVelocity(Quaternionf previous, Quaternionf current) {
        Quaternionf turn = new Quaternionf(current).div(previous).normalize();
        double s = Math.sqrt(turn.x * turn.x + turn.y * turn.y + turn.z * turn.z);
        if (s < 1e-8) return Vec3.ZERO;
        double rate = 40 * Math.atan2(s, Math.abs(turn.w)) / s;
        return new Vec3(turn.x, turn.y, turn.z).scale(turn.w < 0 ? -rate : rate);
    }

    private MovingColliders.@Nullable Shape shape(Entity entity, Object source, @Nullable Packed packed) {
        Cached cache = shapes.get(entity);
        List<AABB> boxes;
        if (source instanceof Optional<?> optional) {
            if (!(optional.orElse(null) instanceof List<?> list) || list.isEmpty() || list.size() > MAX_BOXES) return null;
            if (cache != null && list.equals(cache.boxes)) return cache.shape;
            boxes = new ArrayList<>(list.size());
            for (Object box : list) boxes.add((AABB) box);
        } else if (source != null && packed != null) {
            int size = (int) packed.size.read(source);
            if (size <= 0 || size > MAX_BOXES) return null;
            double[] x = (double[]) packed.x.read(source), y = (double[]) packed.y.read(source);
            double[] z = (double[]) packed.z.read(source), a = (double[]) packed.a.read(source);
            double[] b = (double[]) packed.b.read(source), c = (double[]) packed.c.read(source);
            boxes = null;
            for (int i = 0; i < size; i++) {
                if (boxes == null && cache != null && cache.boxes.size() == size) {
                    AABB old = cache.boxes.get(i);
                    if (old.minX == x[i] - a[i] && old.maxX == x[i] + a[i] && old.minY == y[i] - b[i]
                            && old.maxY == y[i] + b[i] && old.minZ == z[i] - c[i] && old.maxZ == z[i] + c[i]) continue;
                }
                if (boxes == null) {
                    boxes = new ArrayList<>(size);
                    if (i > 0) boxes.addAll(cache.boxes.subList(0, i));
                }
                boxes.add(new AABB(x[i] - a[i], y[i] - b[i], z[i] - c[i], x[i] + a[i], y[i] + b[i], z[i] + c[i]));
            }
            if (boxes == null) return cache.shape;
        } else return null;
        MovingColliders.Shape shape = new MovingColliders.Shape(boxes);
        shapes.put(entity, new Cached(boxes, shape));
        return shape;
    }
}
