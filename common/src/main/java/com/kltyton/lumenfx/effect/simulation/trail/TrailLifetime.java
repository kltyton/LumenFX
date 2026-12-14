package com.kltyton.lumenfx.effect.simulation.trail;

/**
 * Lifetime retention rule for particle ribbon and trail history knots.
 */
public final class TrailLifetime {

    public static boolean retained(double remainingTime) {
        return remainingTime > 0.0;
    }
}
