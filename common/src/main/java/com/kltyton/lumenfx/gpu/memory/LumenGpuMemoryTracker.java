package com.kltyton.lumenfx.gpu.memory;

import java.util.EnumMap;
import java.util.Map;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Thread-safe GPU memory accounting across all LumenFX backends (DirectGL, Blaze3D OpenGL/Vulkan,
 * RenderPearl OpenGL/Vulkan). Tracks live bytes, peak bytes, allocation counts per resource category,
 * and computes real-time memory pressure levels that feed {@code LumenGlobalFxBudget} and
 * {@code LumenGpuResourcePool}.
 */
public final class LumenGpuMemoryTracker {
    public static final long DEFAULT_SOFT_BUDGET_BYTES = 512L * 1024L * 1024L; // 512 MiB

    public enum Category {
        PARTICLE_BUFFER,
        MESH_GEOMETRY,
        TEXTURE,
        VOLUME,
        STAGING,
        FRAMEBUFFER,
        COMPUTE_SCRATCH
    }

    public enum Pressure {
        NORMAL(1.0f),
        ELEVATED(0.8f),
        HIGH(0.5f),
        CRITICAL(0.25f);

        private final float budgetMultiplier;
        Pressure(float budgetMultiplier) { this.budgetMultiplier = budgetMultiplier; }
        /** Recommended global spawn/LOD scale multiplier under this VRAM pressure level. */
        public float budgetMultiplier() { return budgetMultiplier; }
    }

    public record Snapshot(
            long totalLiveBytes,
            long peakTotalBytes,
            long softBudgetBytes,
            float utilization,
            Pressure pressure,
            long totalAllocations,
            long totalReleases,
            Map<Category, Long> bytesByCategory
    ) { }

    public static final LumenGpuMemoryTracker INSTANCE = new LumenGpuMemoryTracker(DEFAULT_SOFT_BUDGET_BYTES);

    private final EnumMap<Category, AtomicLong> liveByCategory = new EnumMap<>(Category.class);
    private final AtomicLong totalLive = new AtomicLong();
    private final AtomicLong peakTotal = new AtomicLong();
    private final AtomicLong allocationCount = new AtomicLong();
    private final AtomicLong releaseCount = new AtomicLong();
    private volatile long softBudgetBytes;

    public LumenGpuMemoryTracker(long softBudgetBytes) {
        this.softBudgetBytes = Math.max(16L * 1024L * 1024L, softBudgetBytes);
        for (Category c : Category.values()) {
            liveByCategory.put(c, new AtomicLong());
        }
    }

    public void setSoftBudgetBytes(long bytes) {
        this.softBudgetBytes = Math.max(16L * 1024L * 1024L, bytes);
    }

    public long softBudgetBytes() {
        return softBudgetBytes;
    }

    public void onAllocate(Category category, long bytes) {
        if (bytes <= 0L) return;
        liveByCategory.get(category).addAndGet(bytes);
        long now = totalLive.addAndGet(bytes);
        allocationCount.incrementAndGet();
        peakTotal.accumulateAndGet(now, Math::max);
    }

    public void onRelease(Category category, long bytes) {
        if (bytes <= 0L) return;
        liveByCategory.get(category).updateAndGet(cur -> Math.max(0L, cur - bytes));
        totalLive.updateAndGet(cur -> Math.max(0L, cur - bytes));
        releaseCount.incrementAndGet();
    }

    public long liveBytes() {
        return totalLive.get();
    }

    public long liveBytes(Category category) {
        return liveByCategory.get(category).get();
    }

    public long peakBytes() {
        return peakTotal.get();
    }

    public float utilization() {
        long budget = softBudgetBytes;
        return budget <= 0L ? 0.0f : (float) ((double) totalLive.get() / (double) budget);
    }

    public Pressure pressure() {
        float u = utilization();
        if (u >= 0.95f) return Pressure.CRITICAL;
        if (u >= 0.85f) return Pressure.HIGH;
        if (u >= 0.65f) return Pressure.ELEVATED;
        return Pressure.NORMAL;
    }

    public Snapshot snapshot() {
        EnumMap<Category, Long> map = new EnumMap<>(Category.class);
        for (Category c : Category.values()) {
            map.put(c, liveByCategory.get(c).get());
        }
        return new Snapshot(
                totalLive.get(),
                peakTotal.get(),
                softBudgetBytes,
                utilization(),
                pressure(),
                allocationCount.get(),
                releaseCount.get(),
                Map.copyOf(map));
    }

    public void reset() {
        for (Category c : Category.values()) {
            liveByCategory.get(c).set(0L);
        }
        totalLive.set(0L);
        peakTotal.set(0L);
        allocationCount.set(0L);
        releaseCount.set(0L);
    }
}
