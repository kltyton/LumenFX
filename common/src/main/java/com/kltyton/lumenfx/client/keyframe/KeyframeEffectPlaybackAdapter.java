package com.kltyton.lumenfx.client.keyframe;

import com.kltyton.lumenfx.api.client.keyframe.KeyframeEffectParams;
import javax.annotation.Nullable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.entity.Entity;

/**
 * Version-neutral runtime SPI decoupling {@link KeyframeEffectManager} from 26.2 {@code Identifier}/{@code VfxEngine}
 * vs 1.20.1/1.21.1/26.1.2 {@code ResourceLocation}/{@code DirectVfxEngine}.
 */
public interface KeyframeEffectPlaybackAdapter {
    interface BoundHandle {
        Object rawHandle();

        boolean isAlive();

        void updatePose(double x, double y, double z,
                        float qx, float qy, float qz, float qw,
                        float scale,
                        @Nullable double[] actorPosition,
                        @Nullable double[] actorVelocityCmPerSec);

        /** 3-axis non-uniform & signed scale overload preserving socket mirroring and axis ratios (C11/C12). */
        default void updatePose(double x, double y, double z,
                                float qx, float qy, float qz, float qw,
                                float scaleX, float scaleY, float scaleZ,
                                @Nullable double[] actorPosition,
                                @Nullable double[] actorVelocityCmPerSec) {
            float uniform = (Math.abs(scaleX) + Math.abs(scaleY) + Math.abs(scaleZ)) / 3.0F;
            updatePose(x, y, z, qx, qy, qz, qw,
                    (Float.isFinite(uniform) && uniform > 1.0e-4F) ? uniform : 1.0F,
                    actorPosition, actorVelocityCmPerSec);
        }

        void setBeamEnd(double x, double y, double z);

        void close();
    }

    boolean hasEffect(String canonicalId);

    @Nullable
    BoundHandle spawn(@Nullable ClientLevel level, String canonicalId,
                      double x, double y, double z, long seed,
                      KeyframeEffectParams params, boolean trackRenderSamples);

    /** Returns whether spawning requires a non-null {@link ClientLevel}. */
    default boolean requiresLevel() {
        return true;
    }

    /** Returns the uniform entity scale across MC 1.20.1..26.2 without binding to version-only methods. */
    default float entityScale(@Nullable Entity entity) {
        return 1.0F;
    }
}
