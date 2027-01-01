package com.kltyton.lumenfx.api.client.physics;

import com.kltyton.lumenfx.effect.GpuDynamics;
import org.jspecify.annotations.Nullable;
import java.util.List;
import java.util.Objects;
import net.minecraft.world.phys.Vec3;

/**
 * Immutable visual fields shared by JSON GPU emitters. World coordinates in blocks.
 * Positive radial strength pushes away from the centre. Negative strength pulls in.
 * For oriented volumes the normalized axis is the long axis. The box is axis-aligned,
 * with extent along Y. The shock front has its peak at 80% of the volume radius.
 */
public record ParticleFields(List<Field> fields, @Nullable SweptMesh collider, List<GpuDynamics.Light> lights,
                             @Nullable GpuParticleEvents events, @Nullable ParticleDomain domain,
                             @Nullable Vec3 windowCenter, ParticleEventPorts eventPorts) {
    public ParticleFields(List<Field> fields, @Nullable SweptMesh collider, List<GpuDynamics.Light> lights,
                          @Nullable GpuParticleEvents events, @Nullable ParticleDomain domain,
                          @Nullable Vec3 windowCenter) {
        this(fields, collider, lights, events, domain, windowCenter, ParticleEventPorts.NONE);
    }

    public ParticleFields withEventPorts(ParticleEventPorts bindings) {
        return new ParticleFields(fields, collider, lights, events, domain, windowCenter, bindings);
    }

    public ParticleFields(List<Field> fields, @Nullable SweptMesh collider, List<GpuDynamics.Light> lights,
                          @Nullable GpuParticleEvents events) {
        this(fields, collider, lights, events, null, null);
    }

    public ParticleFields withDomain(@Nullable ParticleDomain value) {
        return new ParticleFields(fields, collider, lights, events, value, windowCenter, eventPorts);
    }

    /** Move the collision snapshot to a tracked destination without moving the emitter. Null follows its pose. */
    public ParticleFields withWindowCenter(@Nullable Vec3 value) {
        return new ParticleFields(fields, collider, lights, events, domain, value, eventPorts);
    }

    public Vec3 windowAt(Vec3 origin) { return windowCenter == null ? origin : windowCenter; }

    public ParticleFields(List<Field> fields, @Nullable SweptMesh collider, List<GpuDynamics.Light> lights) {
        this(fields, collider, lights, null);
    }
    /** Connect an opt-in, delayed event stream. Pass null to stop recording future frames. */
    public ParticleFields withEvents(@Nullable GpuParticleEvents stream) {
        return new ParticleFields(fields, collider, lights, stream, domain, windowCenter, eventPorts);
    }

    public ParticleFields(List<Field> fields) { this(fields, null, List.of()); }
    public ParticleFields(List<Field> fields, @Nullable SweptMesh collider) { this(fields, collider, List.of()); }
    public ParticleFields withCollider(@Nullable SweptMesh mesh) { return new ParticleFields(fields, mesh, lights, events, domain, windowCenter, eventPorts); }

    /** Replace authored lights for advanced smoke/fire. Positions are emitter-relative. Empty restores the asset. */
    public ParticleFields withLights(List<GpuDynamics.Light> value) { return new ParticleFields(fields, collider, value, events, domain, windowCenter, eventPorts); }
    public static final ParticleFields EMPTY = new ParticleFields(List.of());
    public enum Kind { DIRECTIONAL, RADIAL, VORTEX, DRAG, MAGNETIC, SHOCK_FRONT, GRAVITY_WELL }
    public enum Shape { SPHERE, BOX, CAPSULE, CYLINDER, CONE, SLAB }

    public ParticleFields {
        if (windowCenter != null && !(windowCenter.lengthSqr() <= 1e18))
            throw new IllegalArgumentException("Invalid world window");
        Objects.requireNonNull(eventPorts);
        fields = List.copyOf(fields);
        lights = List.copyOf(lights);
        if (lights.size() > 4) throw new IllegalArgumentException("At most four volume lights per snapshot");
        if (fields.size() > 32) throw new IllegalArgumentException("At most 32 fields per snapshot");
    }

    public record Field(Kind kind, Shape shape, Vec3 center, Vec3 axis, float radius,
                        float halfLength, float strength, float falloff) {
        public Field {
            Objects.requireNonNull(kind);
            Objects.requireNonNull(shape);
            if (!(center.lengthSqr() <= 1e18 && axis.lengthSqr() >= 1e-8 && axis.lengthSqr() <= 1e18
                    && radius >= 0.001f && radius <= 4096 && halfLength >= 0.001f && halfLength <= 4096
                    && Math.abs(strength) <= 4096 && falloff >= 0 && falloff <= 16))
                throw new IllegalArgumentException("Invalid particle field geometry or force");
            axis = axis.normalize();
        }

        public static Field sphere(Kind kind, Vec3 center, Vec3 axis, float radius, float strength) {
            return new Field(kind, Shape.SPHERE, center, axis, radius, radius, strength, 1);
        }
    }
}
