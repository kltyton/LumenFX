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

    @Test
    void externalBuffersCloseExactlyOnceAndNeverCrossAccountingBoundaries() {
        var tracker = new LumenGpuMemoryTracker(64L << 20);
        var category = LumenGpuMemoryTracker.Category.STAGING;
        tracker.onAllocate(category, 4096); // unrelated live memory must survive all evictions
        var closed = new AtomicInteger();
        try (var pool = new LumenGpuResourcePool(tracker, 1)) {
            for (int i = 0; i < 4; i++) {
                var external = pool.acquireTrackedExternally(category, 1, 500, bytes -> {
                    tracker.onAllocate(category, bytes);
                    return new StubBuffer(bytes, 1, closed) {
                        @Override public void close() {
                            if (!isClosed()) tracker.onRelease(category, bytes);
                            super.close();
                        }
                    };
                });
                pool.releaseTrackedExternally(external, category, 1, i);
                var managed = pool.acquire(category, 1, 500, bytes -> new StubBuffer(bytes, 1, closed));
                assertNotSame(external, managed);
                pool.release(managed, category, 1, i);
                assertEquals(5120, tracker.liveBytes());
                if (i == 0) continue; // next iteration exercises both kinds of cache hit
                if (i == 2) external.close();
                if (i < 3) {
                    assertEquals(2, pool.reclaimIdle(201, 120));
                    assertEquals(4096, tracker.liveBytes());
                }
            }
            assertEquals(2, pool.hitCount());
        }
        assertEquals(6, closed.get());
        assertEquals(6, tracker.snapshot().totalReleases());
        assertEquals(4096, tracker.liveBytes(category));
        assertEquals(4096, tracker.liveBytes());
    }

    @Test
    void alignedAllocationsKeepActualSizesAndNeverSatisfyLargerRequests() {
        var tracker = new LumenGpuMemoryTracker(64L << 20);
        var category = LumenGpuMemoryTracker.Category.STAGING;
        var closed = new AtomicInteger();
        try (var pool = new LumenGpuResourcePool(tracker, 1)) {
            var first = pool.acquire(category, 1, 500, bytes -> new StubBuffer(768, 1, closed));
            var second = pool.acquire(category, 1, 500, bytes -> new StubBuffer(bytes, 1, closed));
            pool.release(first, category, 1, 0);
            assertEquals(768, pool.pooledBytes());
            var large = pool.acquire(category, 1, 1024, bytes -> new StubBuffer(bytes, 1, closed));
            assertEquals(1024, large.size());
            pool.release(second, category, 1, 1);
            assertTrue(first.isClosed());
            pool.release(large, category, 1, 1);
            assertEquals(1536, tracker.liveBytes());
            assertEquals(1536, pool.pooledBytes());
            assertThrows(IllegalStateException.class, () ->
                    pool.acquire(category, 1, 2048, bytes -> new StubBuffer(1024, 1, closed)));
            assertThrows(IllegalArgumentException.class, () -> LumenGpuResourcePool.bucketSize(Long.MAX_VALUE));
        }
        assertEquals(0, tracker.liveBytes());
        assertEquals(4, closed.get());
    }

    private static class StubBuffer implements LumenGpuBuffer {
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
