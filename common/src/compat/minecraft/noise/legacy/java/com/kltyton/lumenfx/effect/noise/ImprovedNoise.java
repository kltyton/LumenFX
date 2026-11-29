package com.kltyton.lumenfx.effect.noise;

import net.minecraft.util.RandomSource;

/**
 * Wraps MC 1.20.1–26.2's {@link net.minecraft.world.level.levelgen.synth.ImprovedNoise} under the unified
 * LumenFX package; overridden on MC 26.3 to delegate to {@code PerlinNoise}.
 */
public final class ImprovedNoise {
    private final net.minecraft.world.level.levelgen.synth.ImprovedNoise delegate;

    public ImprovedNoise(RandomSource random) {
        this.delegate = new net.minecraft.world.level.levelgen.synth.ImprovedNoise(random);
    }

    public double noise(double x, double y, double z) {
        return delegate.noise(x, y, z);
    }

    public double noiseWithDerivative(double x, double y, double z, double[] derivativeOut) {
        return delegate.noiseWithDerivative(x, y, z, derivativeOut);
    }
}
