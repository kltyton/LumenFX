package com.kltyton.lumenfx.client.simulation.budget;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import com.kltyton.lumenfx.gpu.memory.LumenGpuResourcePool;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class GlobalFxBudgetAndMemoryPoolTest {

    @AfterEach
    void resetSingletons() {
        LumenGlobalFxBudget.INSTANCE.reset();
        LumenGlobalFxBudget.INSTANCE.configure(
                LumenGlobalFxBudget.DEFAULT_MAX_ACTIVE_PARTICLES,
                LumenGlobalFxBudget.DEFAULT_TARGET_SIM_MS,
                LumenGlobalFxBudget.DEFAULT_TARGET_RENDER_MS);
        LumenGpuMemoryTracker.INSTANCE.reset();
        LumenGpuResourcePool.INSTANCE.close();
    }

    @Test
    void dynamicLodTiersAndGlobalBudgetPressureScaleDeterministically() {
        var distances = LumenDynamicLodPolicy.LodDistances.DEFAULT;
        assertEquals(LumenDynamicLodPolicy.Tier.FULL,
                LumenDynamicLodPolicy.evaluate(8.0 * 8.0, distances, 0.2f, LumenGpuMemoryTracker.Pressure.NORMAL));
        assertEquals(LumenDynamicLodPolicy.Tier.REDUCED,
                LumenDynamicLodPolicy.evaluate(40.0 * 40.0, distances, 0.2f, LumenGpuMemoryTracker.Pressure.NORMAL));
        assertEquals(LumenDynamicLodPolicy.Tier.MINIMAL,
                LumenDynamicLodPolicy.evaluate(100.0 * 100.0, distances, 0.2f, LumenGpuMemoryTracker.Pressure.NORMAL));
        assertEquals(LumenDynamicLodPolicy.Tier.CULLED,
                LumenDynamicLodPolicy.evaluate(200.0 * 200.0, distances, 0.2f, LumenGpuMemoryTracker.Pressure.NORMAL));

        LumenGlobalFxBudget budget = LumenGlobalFxBudget.INSTANCE;
        budget.reset();
        budget.configure(1000, 3.5f, 4.0f);
        budget.recordActiveParticles(LumenGlobalFxBudget.EngineKind.STANDARD_VFX, 600);
        budget.recordActiveParticles(LumenGlobalFxBudget.EngineKind.NIAGARA, 350);
        budget.beginFrame(); // computes combinedPressure = 950/1000 = 0.95
        assertTrue(budget.combinedPressure() >= 0.94f);
        int throttled = budget.scaleSpawnCount(100, LumenDynamicLodPolicy.Tier.REDUCED);
        assertTrue(throttled > 0 && throttled < 60, "Expected throttled spawn count under pressure: " + throttled);
        assertEquals(0, budget.scaleSpawnCount(100, LumenDynamicLodPolicy.Tier.CULLED));
    }

    @Test
    void memoryTrackerAndLruPoolTrackReuseAndEvictIdleGpuBuffers() {
        LumenGpuMemoryTracker tracker = new LumenGpuMemoryTracker(64L * 1024L * 1024L);
        tracker.onAllocate(LumenGpuMemoryTracker.Category.PARTICLE_BUFFER, 4096);
        tracker.onAllocate(LumenGpuMemoryTracker.Category.TEXTURE, 8192);
        assertEquals(12288L, tracker.liveBytes());
        assertEquals(12288L, tracker.peakBytes());
        tracker.onRelease(LumenGpuMemoryTracker.Category.PARTICLE_BUFFER, 4096);
        assertEquals(8192L, tracker.liveBytes());
        assertEquals(12288L, tracker.peakBytes());

        AtomicInteger closed = new AtomicInteger();
        try (LumenGpuResourcePool pool = new LumenGpuResourcePool(tracker, 4)) {
            LumenGpuBuffer b1 = pool.acquire(LumenGpuMemoryTracker.Category.STAGING, LumenGpuBuffer.USAGE_MAP_WRITE, 500,
                    size -> new StubBuffer(size, LumenGpuBuffer.USAGE_MAP_WRITE, closed));
            assertEquals(512L, b1.size());
            assertEquals(1L, pool.missCount());

            pool.release(b1, LumenGpuMemoryTracker.Category.STAGING, LumenGpuBuffer.USAGE_MAP_WRITE, 10L);
            assertEquals(1L, pool.pooledCount());

            LumenGpuBuffer reused = pool.acquire(LumenGpuMemoryTracker.Category.STAGING, LumenGpuBuffer.USAGE_MAP_WRITE, 400,
                    size -> new StubBuffer(size, LumenGpuBuffer.USAGE_MAP_WRITE, closed));
            assertSame(b1, reused);
            assertEquals(1L, pool.hitCount());

            pool.release(reused, LumenGpuMemoryTracker.Category.STAGING, LumenGpuBuffer.USAGE_MAP_WRITE, 10L);
            int evicted = pool.reclaimIdle(200L, 120);
            assertEquals(1, evicted);
            assertEquals(1, closed.get());
            assertEquals(0L, pool.pooledCount());
        }
    }

    private static final class StubBuffer implements LumenGpuBuffer {
        private final long size;
        private final int usage;
        private final AtomicInteger closeCounter;
        private boolean closed;

        StubBuffer(long size, int usage, AtomicInteger closeCounter) {
            this.size = size;
            this.usage = usage;
            this.closeCounter = closeCounter;
        }

        @Override public long size() { return size; }
        @Override public int usage() { return usage; }
        @Override public boolean isClosed() { return closed; }
        @Override public LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            throw new UnsupportedOperationException();
        }
        @Override public void close() {
            if (!closed) {
                closed = true;
                closeCounter.incrementAndGet();
            }
        }
    }
}
