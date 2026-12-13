package com.kltyton.lumenfx.client.playback;

import java.util.concurrent.atomic.AtomicInteger;

/**
 * Tracks client particle-engine tick cadence and world-wipe generations for active effect scopes.
 */
public final class ParticleWorldClock {
    public static final ParticleWorldClock INSTANCE = new ParticleWorldClock();

    private final AtomicInteger wipeGeneration = new AtomicInteger(1);

    private ParticleWorldClock() { }

    public int generation() {
        return wipeGeneration.get();
    }

    public void onWipe() {
        wipeGeneration.incrementAndGet();
    }

    public void onEngineTick() {
        // Hook reserved for client particle-engine tick synchronization.
    }
}
