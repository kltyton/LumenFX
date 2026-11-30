package com.kltyton.lumenfx.api.client.effekseer;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import java.util.Objects;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Client-side entry point for playing Effekseer ({@code .efkefc}/{@code .efk}) effects on
 * LumenFX's unified OpenGL/Vulkan runtime, mirroring AAA Particles' {@code AAALevel.addParticle}
 * ergonomics without requiring native OpenGL-only libraries.
 */
public final class EffekseerEffects {
    private EffekseerEffects() { }

    public static boolean hasEffect(Identifier effectId) {
        return VfxEffects.hasEffect(effectId);
    }

    /** Spawns an Effekseer effect described by {@code info} into {@code level}. */
    public static EffectHandle spawn(ClientLevel level, EffekseerEmitterInfo info) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(info, "info");
        Entity bound = info.boundEntity();
        Vec3 spawnPos = bound != null
                ? bound.position().add(info.entitySpaceOffset())
                : info.position();
        long seed = info.isSeedExplicit() ? info.seed() : level.getRandom().nextLong();

        EffectHandle handle = VfxEffects.spawn(level, info.effectId(), spawnPos, seed);
        if (!handle.isAlive()) {
            return handle;
        }
        handle.setPose(info.toPose(spawnPos));
        handle.setColor(info.red(), info.green(), info.blue(), info.alpha());

        float[] inputs = info.dynamicInputs();
        for (int i = 0; i < 4; i++) {
            if (info.hasDynamicInput(i)) {
                setDynamicInput(handle, i, inputs[i]);
            }
            if (info.hasTrigger(i)) {
                sendTrigger(handle, i);
            }
        }
        return handle;
    }

    /** Publishes Effekseer dynamic input slot {@code index} ({@code 0..3}) on a live handle. */
    public static void setDynamicInput(EffectHandle handle, int index, float value) {
        Objects.requireNonNull(handle, "handle");
        if (index < 0 || index >= 4) {
            throw new IndexOutOfBoundsException("Effekseer dynamic input index must be in 0..3, got " + index);
        }
        handle.setParameter("effekseer.dynamic_input_" + index, value);
    }

    /** Fires Effekseer trigger slot {@code index} ({@code 0..3}) on a live handle. */
    public static void sendTrigger(EffectHandle handle, int index) {
        Objects.requireNonNull(handle, "handle");
        if (index < 0 || index >= 4) {
            throw new IndexOutOfBoundsException("Effekseer trigger index must be in 0..3, got " + index);
        }
        handle.setParameter("effekseer.trigger_" + index, 1.0f);
    }
}
