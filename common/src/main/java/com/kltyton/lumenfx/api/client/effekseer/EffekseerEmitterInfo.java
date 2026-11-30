package com.kltyton.lumenfx.api.client.effekseer;

import com.kltyton.lumenfx.api.client.EffectHandle;
import java.util.Arrays;
import java.util.Objects;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Fluent emitter descriptor modeled after AAA Particles' {@code ParticleEmitterInfo}, enabling
 * drop-in spawning of Effekseer ({@code .efkefc}/{@code .efk}) effects on LumenFX's unified
 * OpenGL/Vulkan runtime with YXZ Euler rotation, non-uniform scaling, tint color, dynamic inputs,
 * triggers, and optional entity attachment.
 */
public final class EffekseerEmitterInfo {
    private final Identifier effectId;
    private Vec3 position = Vec3.ZERO;
    private float rotXRad;
    private float rotYRad;
    private float rotZRad;
    private float scaleX = 1.0f;
    private float scaleY = 1.0f;
    private float scaleZ = 1.0f;
    private float red = 1.0f;
    private float green = 1.0f;
    private float blue = 1.0f;
    private float alpha = 1.0f;
    private final float[] dynamicInputs = new float[4];
    private final boolean[] dynamicInputsSet = new boolean[4];
    private final boolean[] triggers = new boolean[4];
    private long seed;
    private boolean seedExplicit;
    private @Nullable Entity boundEntity;
    private Vec3 entitySpaceOffset = Vec3.ZERO;

    private EffekseerEmitterInfo(Identifier effectId) {
        this.effectId = Objects.requireNonNull(effectId, "effectId");
    }

    public static EffekseerEmitterInfo create(Identifier effectId) {
        return new EffekseerEmitterInfo(effectId);
    }

    public EffekseerEmitterInfo position(Vec3 pos) {
        this.position = Objects.requireNonNull(pos, "pos");
        return this;
    }

    public EffekseerEmitterInfo position(double x, double y, double z) {
        return position(new Vec3(x, y, z));
    }

    /** Sets Euler rotation in radians using Effekseer / AAA Particles YXZ convention. */
    public EffekseerEmitterInfo rotation(float xRad, float yRad, float zRad) {
        this.rotXRad = xRad;
        this.rotYRad = yRad;
        this.rotZRad = zRad;
        return this;
    }

    public EffekseerEmitterInfo scale(float uniformScale) {
        return scale(uniformScale, uniformScale, uniformScale);
    }

    public EffekseerEmitterInfo scale(float sx, float sy, float sz) {
        if (!Float.isFinite(sx) || !Float.isFinite(sy) || !Float.isFinite(sz) || sx <= 0f || sy <= 0f || sz <= 0f) {
            throw new IllegalArgumentException("Scale components must be positive finite numbers");
        }
        this.scaleX = sx;
        this.scaleY = sy;
        this.scaleZ = sz;
        return this;
    }

    public EffekseerEmitterInfo color(float r, float g, float b, float a) {
        this.red = r;
        this.green = g;
        this.blue = b;
        this.alpha = a;
        return this;
    }

    /** Sets Effekseer dynamic input slot {@code index} ({@code 0..3}). */
    public EffekseerEmitterInfo dynamicInput(int index, float value) {
        if (index < 0 || index >= 4) {
            throw new IndexOutOfBoundsException("Effekseer dynamic input index must be in 0..3, got " + index);
        }
        this.dynamicInputs[index] = value;
        this.dynamicInputsSet[index] = true;
        return this;
    }

    /** Schedules Effekseer trigger {@code index} ({@code 0..3}) on spawn. */
    public EffekseerEmitterInfo trigger(int index) {
        if (index < 0 || index >= 4) {
            throw new IndexOutOfBoundsException("Effekseer trigger index must be in 0..3, got " + index);
        }
        this.triggers[index] = true;
        return this;
    }

    public EffekseerEmitterInfo seed(long seed) {
        this.seed = seed;
        this.seedExplicit = true;
        return this;
    }

    public EffekseerEmitterInfo bindOnEntity(Entity entity) {
        this.boundEntity = Objects.requireNonNull(entity, "entity");
        return this;
    }

    public EffekseerEmitterInfo entitySpaceOffset(double x, double y, double z) {
        this.entitySpaceOffset = new Vec3(x, y, z);
        return this;
    }

    public Identifier effectId() { return effectId; }
    public Vec3 position() { return position; }
    public float rotXRad() { return rotXRad; }
    public float rotYRad() { return rotYRad; }
    public float rotZRad() { return rotZRad; }
    public float scaleX() { return scaleX; }
    public float scaleY() { return scaleY; }
    public float scaleZ() { return scaleZ; }
    public float red() { return red; }
    public float green() { return green; }
    public float blue() { return blue; }
    public float alpha() { return alpha; }
    public float[] dynamicInputs() { return Arrays.copyOf(dynamicInputs, 4); }
    public boolean hasDynamicInput(int index) { return index >= 0 && index < 4 && dynamicInputsSet[index]; }
    public boolean hasTrigger(int index) { return index >= 0 && index < 4 && triggers[index]; }
    public boolean isSeedExplicit() { return seedExplicit; }
    public long seed() { return seed; }
    public @Nullable Entity boundEntity() { return boundEntity; }
    public Vec3 entitySpaceOffset() { return entitySpaceOffset; }

    /** Computes the normalized {@link EffectHandle.Pose} matching Effekseer / AAA Particles YXZ Euler order. */
    public EffectHandle.Pose toPose(Vec3 worldPos) {
        Quaternionf q = new Quaternionf().rotationYXZ(rotYRad, rotXRad, rotZRad);
        return new EffectHandle.Pose(worldPos, q.x, q.y, q.z, q.w, scaleX, scaleY, scaleZ);
    }
}
