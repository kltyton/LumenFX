package com.kltyton.lumenfx.client.simulation.budget;

import com.kltyton.lumenfx.api.client.physics.GpuPhysicsBudget;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Unified cross-engine particle budget coordinator governing all LumenFX particle pipelines
 * (Sprite/Mesh/Ribbon, Effekseer, GPU JSON, and Niagara). Combines rolling simulation/render
 * frame times, active particle count ceilings, and {@link LumenGpuMemoryTracker} VRAM pressure to
 * compute smooth spawn scaling and dynamic LOD degradation.
 */
public final class LumenGlobalFxBudget {
    public static final int DEFAULT_MAX_ACTIVE_PARTICLES = 65_536;
    public static final float DEFAULT_TARGET_SIM_MS = 3.5f;
    public static final float DEFAULT_TARGET_RENDER_MS = 4.0f;

    public enum EngineKind {
        STANDARD_VFX,
        EFFEKSEER,
        GPU_JSON,
        NIAGARA
    }

    public record Snapshot(
            long frameIndex,
            int totalActiveParticles,
            int maxActiveParticles,
            float smoothedSimMs,
            float smoothedRenderMs,
            float combinedPressure,
            LumenGpuMemoryTracker.Pressure vramPressure,
            int culledEffectsLastFrame,
            Map<EngineKind, Integer> activeByEngine
    ) { }

    public static final LumenGlobalFxBudget INSTANCE = new LumenGlobalFxBudget(
            LumenGpuMemoryTracker.INSTANCE, DEFAULT_MAX_ACTIVE_PARTICLES, DEFAULT_TARGET_SIM_MS, DEFAULT_TARGET_RENDER_MS);

    private final LumenGpuMemoryTracker memoryTracker;
    private final EnumMap<EngineKind, Integer> currentParticles = new EnumMap<>(EngineKind.class);
    private volatile int maxActiveParticles;
    private volatile float targetSimMs;
    private volatile float targetRenderMs;

    private long frameIndex;
    private long frameSimNanos;
    private long frameRenderNanos;
    private float smoothedSimMs;
    private float smoothedRenderMs;
    private int lastTotalParticles;
    private int culledThisFrame;
    private int culledLastFrame;
    private float combinedPressure;
    private long pressureSince;
    private int pressureDirection;
    private volatile float physicsBirthScale = 1.0f;

    public LumenGlobalFxBudget(
            LumenGpuMemoryTracker memoryTracker,
            int maxActiveParticles,
            float targetSimMs,
            float targetRenderMs
    ) {
        this.memoryTracker = Objects.requireNonNull(memoryTracker, "memoryTracker");
        this.maxActiveParticles = Math.max(256, maxActiveParticles);
        this.targetSimMs = Math.max(0.25f, targetSimMs);
        this.targetRenderMs = Math.max(0.25f, targetRenderMs);
        for (EngineKind kind : EngineKind.values()) {
            currentParticles.put(kind, 0);
        }
    }

    public synchronized void configure(int maxActiveParticles, float targetSimMs, float targetRenderMs) {
        this.maxActiveParticles = Math.max(256, maxActiveParticles);
        this.targetSimMs = Math.max(0.25f, targetSimMs);
        this.targetRenderMs = Math.max(0.25f, targetRenderMs);
    }

    /** Advances to a new frame, updating exponential moving averages and combined budget pressure. */
    public synchronized void beginFrame() {
        float simMs = (float) (frameSimNanos * 1e-6);
        float renderMs = (float) (frameRenderNanos * 1e-6);
        if (frameIndex == 0L) {
            smoothedSimMs = simMs;
            smoothedRenderMs = renderMs;
        } else {
            smoothedSimMs = smoothedSimMs * 0.8f + simMs * 0.2f;
            smoothedRenderMs = smoothedRenderMs * 0.8f + renderMs * 0.2f;
        }
        int total = 0;
        for (int v : currentParticles.values()) total += v;
        lastTotalParticles = total;
        culledLastFrame = culledThisFrame;

        float particlePressure = (float) total / (float) maxActiveParticles;
        float simPressure = smoothedSimMs / targetSimMs;
        float renderPressure = smoothedRenderMs / targetRenderMs;
        float vramFactor = switch (memoryTracker.pressure()) {
            case NORMAL -> 0.0f;
            case ELEVATED -> 0.85f;
            case HIGH -> 1.15f;
            case CRITICAL -> 1.65f;
        };
        combinedPressure = Math.max(Math.max(particlePressure, Math.max(simPressure, renderPressure)), vramFactor);

        updatePhysicsPressure(combinedPressure, System.nanoTime(), GpuPhysicsBudget.current().adaptive());
        frameIndex++;
        frameSimNanos = 0L;
        frameRenderNanos = 0L;
        culledThisFrame = 0;
        for (EngineKind kind : EngineKind.values()) {
            currentParticles.put(kind, 0);
        }
    }

    public synchronized void recordActiveParticles(EngineKind kind, int count) {
        if (count <= 0) return;
        currentParticles.put(kind, currentParticles.get(kind) + count);
    }

    public synchronized void recordSimulationNanos(long nanos) {
        if (nanos > 0L) frameSimNanos += nanos;
    }

    public synchronized void recordRenderNanos(long nanos) {
        if (nanos > 0L) frameRenderNanos += nanos;
    }

    public synchronized void recordCulledEffect() {
        culledThisFrame++;
    }

    public synchronized LumenDynamicLodPolicy.Tier evaluateLod(double distanceSq, LumenDynamicLodPolicy.LodDistances distances) {
        return LumenDynamicLodPolicy.evaluate(distanceSq, distances, combinedPressure, memoryTracker.pressure());
    }

    /** Computes an effective spawn count scaled by both LOD tier and remaining global particle headroom. */
    public synchronized int scaleSpawnCount(int requested, LumenDynamicLodPolicy.Tier tier) {
        if (requested <= 0 || tier == null || !tier.isVisible()) return 0;
        int currentTotal = 0;
        for (int v : currentParticles.values()) currentTotal += v;
        int remaining = Math.max(0, maxActiveParticles - currentTotal);
        if (remaining == 0) return 0;
        float pressureScale = combinedPressure <= 0.85f ? 1.0f : Math.max(0.2f, 1.0f / combinedPressure);
        float effective = tier.spawnScale() * pressureScale * memoryTracker.pressure().budgetMultiplier();
        int scaled = Math.max(1, Math.round(requested * effective));
        return Math.min(remaining, scaled);
    }

    /** Hysteresis uses elapsed time so a fast renderer cannot accelerate the quality changes. */
    void updatePhysicsPressure(float pressure, long now, boolean enabled) {
        if (!enabled) {
            physicsBirthScale = 1.0f;
            pressureDirection = 0;
            return;
        }
        int direction = pressure > 1.10f ? -1 : pressure < 0.75f ? 1 : 0;
        if (direction != pressureDirection) {
            pressureDirection = direction;
            pressureSince = now;
        }
        if (direction == 0 || now - pressureSince < (direction < 0 ? 500_000_000L : 2_000_000_000L)) return;
        physicsBirthScale = Math.max(0.25f, Math.min(1.0f, physicsBirthScale + 0.125f * direction));
        pressureSince = now;
    }

    public float physicsBirthScale() { return physicsBirthScale; }

    public synchronized float combinedPressure() { return combinedPressure; }
    public synchronized long frameIndex() { return frameIndex; }

    public synchronized Snapshot snapshot() {
        return new Snapshot(
                frameIndex,
                lastTotalParticles,
                maxActiveParticles,
                smoothedSimMs,
                smoothedRenderMs,
                combinedPressure,
                memoryTracker.pressure(),
                culledLastFrame,
                Map.copyOf(currentParticles));
    }

    public synchronized void reset() {
        frameIndex = 0L;
        frameSimNanos = 0L;
        frameRenderNanos = 0L;
        smoothedSimMs = 0f;
        smoothedRenderMs = 0f;
        lastTotalParticles = 0;
        culledThisFrame = 0;
        culledLastFrame = 0;
        combinedPressure = 0f;
        pressureDirection = 0;
        physicsBirthScale = 1.0f;
        for (EngineKind kind : EngineKind.values()) currentParticles.put(kind, 0);
    }
}
