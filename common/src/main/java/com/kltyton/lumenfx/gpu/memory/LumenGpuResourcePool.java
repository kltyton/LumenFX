package com.kltyton.lumenfx.gpu.memory;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker.Category;
import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker.Pressure;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongFunction;

/**
 * LRU pooled GPU buffer manager for staging, indirect-draw, and compute scratch allocations.
 * Buckets sizes to powers of two, recycles idle buffers across frames, and automatically evicts
 * stale entries under VRAM pressure reported by {@link LumenGpuMemoryTracker}.
 */
public final class LumenGpuResourcePool implements AutoCloseable {
    public static final int DEFAULT_MAX_IDLE_FRAMES = 120;
    public static final int DEFAULT_MAX_POOLED_PER_BUCKET = 8;
    private static final long MIN_BUCKET_BYTES = 256L;
    private static final long MAX_POOLABLE_BYTES = 64L * 1024L * 1024L;

    public static final LumenGpuResourcePool INSTANCE = new LumenGpuResourcePool(LumenGpuMemoryTracker.INSTANCE);

    // Self-reporting buffers own both accounting operations, including after a cache hit.
    private record BucketKey(Category category, int usage, long bucketBytes, boolean poolTracked) { }
    private record PooledEntry(LumenGpuBuffer buffer, long lastUsedFrame, long bytes) { }

    private final LumenGpuMemoryTracker tracker;
    private final Map<BucketKey, Deque<PooledEntry>> buckets = new HashMap<>();
    private final int maxPerBucket;
    private long pooledCount;
    private long pooledBytes;
    private long hitCount;
    private long missCount;
    private long evictionCount;

    public LumenGpuResourcePool(LumenGpuMemoryTracker tracker) {
        this(tracker, DEFAULT_MAX_POOLED_PER_BUCKET);
    }

    public LumenGpuResourcePool(LumenGpuMemoryTracker tracker, int maxPerBucket) {
        this.tracker = Objects.requireNonNull(tracker, "tracker");
        this.maxPerBucket = Math.max(1, maxPerBucket);
    }

    public static long bucketSize(long requestedBytes) {
        long clamped = Math.max(MIN_BUCKET_BYTES, requestedBytes);
        if (clamped > (1L << 62)) throw new IllegalArgumentException("GPU buffer bucket overflow: " + requestedBytes);
        long highest = Long.highestOneBit(clamped);
        return highest == clamped ? clamped : highest << 1;
    }

    /** Acquires a reusable buffer of at least {@code minBytes} or allocates a fresh one via {@code allocator}. */
    public synchronized LumenGpuBuffer acquire(
            Category category,
            int usage,
            long minBytes,
            LongFunction<LumenGpuBuffer> allocator
    ) {
        return acquire(category, usage, minBytes, allocator, true);
    }

    /**
     * Acquires a reusable buffer when the allocator's created buffers already report allocations to
     * {@link LumenGpuMemoryTracker} directly (such as {@code Blaze3dGpuBuffer} / {@code DirectGlBuffer}).
     */
    public synchronized LumenGpuBuffer acquireTrackedExternally(
            Category category,
            int usage,
            long minBytes,
            LongFunction<LumenGpuBuffer> allocator
    ) {
        return acquire(category, usage, minBytes, allocator, false);
    }

    private LumenGpuBuffer acquire(
            Category category,
            int usage,
            long minBytes,
            LongFunction<LumenGpuBuffer> allocator,
            boolean trackAllocation
    ) {
        long bucket = bucketSize(minBytes);
        BucketKey key = new BucketKey(category, usage, bucket, trackAllocation);
        Deque<PooledEntry> deque = buckets.get(key);
        if (deque != null) {
            while (!deque.isEmpty()) {
                PooledEntry entry = deque.removeFirst(); // MRU reuse
                pooledCount--;
                pooledBytes -= entry.bytes();
                if (!entry.buffer().isClosed()) {
                    hitCount++;
                    return entry.buffer();
                }
                if (key.poolTracked()) tracker.onRelease(category, entry.bytes());
            }
        }
        missCount++;
        LumenGpuBuffer created = Objects.requireNonNull(allocator.apply(bucket), "allocator returned null");
        long actual = created.size();
        if (created.isClosed() || actual < bucket) {
            if (!created.isClosed()) created.close();
            throw new IllegalStateException("Invalid GPU allocation of " + actual + " bytes for bucket " + bucket);
        }
        if (trackAllocation) tracker.onAllocate(category, actual);
        return created;
    }

    /** Returns a buffer to the LRU pool (or closes it immediately if oversized or under CRITICAL pressure). */
    public synchronized void release(LumenGpuBuffer buffer, Category category, int usage, long currentFrame) {
        release(buffer, category, usage, currentFrame, true);
    }

    /** Returns an externally memory-tracked buffer to the LRU pool without double-decrementing VRAM counters. */
    public synchronized void releaseTrackedExternally(LumenGpuBuffer buffer, Category category, int usage, long currentFrame) {
        release(buffer, category, usage, currentFrame, false);
    }

    private void release(LumenGpuBuffer buffer, Category category, int usage, long currentFrame, boolean trackRelease) {
        if (buffer == null) return;
        long bytes = buffer.size();
        if (buffer.isClosed()) {
            if (trackRelease) tracker.onRelease(category, bytes);
            return;
        }
        Pressure pressure = tracker.pressure();
        if (bytes < MIN_BUCKET_BYTES || bytes > MAX_POOLABLE_BYTES || pressure == Pressure.CRITICAL) {
            buffer.close();
            if (trackRelease) tracker.onRelease(category, bytes);
            evictionCount++;
            return;
        }
        // An aligned allocation can be larger than requested but smaller than the next bucket.
        BucketKey key = new BucketKey(category, usage, Long.highestOneBit(bytes), trackRelease);
        Deque<PooledEntry> deque = buckets.computeIfAbsent(key, ignored -> new ArrayDeque<>());
        int limit = pressure == Pressure.HIGH ? Math.max(1, maxPerBucket / 2) : maxPerBucket;
        if (deque.size() >= limit) {
            evict(key, deque.removeLast());
        }
        deque.addFirst(new PooledEntry(buffer, currentFrame, bytes));
        pooledCount++;
        pooledBytes += bytes;
    }

    private void evict(BucketKey key, PooledEntry entry) {
        pooledCount--;
        pooledBytes -= entry.bytes();
        if (!entry.buffer().isClosed()) entry.buffer().close();
        if (key.poolTracked()) tracker.onRelease(key.category(), entry.bytes());
        evictionCount++;
    }

    /** Evicts pooled buffers idle longer than {@code maxIdleFrames} (tightened automatically under pressure). */
    public synchronized int reclaimIdle(long currentFrame, int maxIdleFrames) {
        Pressure pressure = tracker.pressure();
        int effectiveIdle = switch (pressure) {
            case NORMAL -> Math.max(1, maxIdleFrames);
            case ELEVATED -> Math.max(1, maxIdleFrames / 2);
            case HIGH -> Math.max(1, maxIdleFrames / 4);
            case CRITICAL -> 0;
        };
        int evicted = 0;
        Iterator<Map.Entry<BucketKey, Deque<PooledEntry>>> mapIt = buckets.entrySet().iterator();
        while (mapIt.hasNext()) {
            var mapEntry = mapIt.next();
            BucketKey key = mapEntry.getKey();
            Deque<PooledEntry> deque = mapEntry.getValue();
            Iterator<PooledEntry> it = deque.iterator();
            while (it.hasNext()) {
                PooledEntry entry = it.next();
                long age = currentFrame - entry.lastUsedFrame();
                if (entry.buffer().isClosed() || age >= effectiveIdle) {
                    it.remove();
                    evict(key, entry);
                    evicted++;
                }
            }
            if (deque.isEmpty()) mapIt.remove();
        }
        return evicted;
    }

    public synchronized long pooledCount() { return pooledCount; }
    public synchronized long pooledBytes() { return pooledBytes; }
    public synchronized long hitCount() { return hitCount; }
    public synchronized long missCount() { return missCount; }
    public synchronized long evictionCount() { return evictionCount; }

    @Override
    public synchronized void close() {
        for (var entry : buckets.entrySet()) {
            BucketKey key = entry.getKey();
            for (PooledEntry pooled : entry.getValue()) {
                evict(key, pooled);
            }
        }
        buckets.clear();
        pooledCount = 0L;
        pooledBytes = 0L;
    }
}
