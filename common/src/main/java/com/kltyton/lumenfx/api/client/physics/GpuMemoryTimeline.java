package com.kltyton.lumenfx.api.client.physics;

import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import com.kltyton.lumenfx.gpu.memory.LumenGpuResourcePool;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.jspecify.annotations.Nullable;

/**
 * Bounded low-frequency memory telemetry, including frames with no JSON emitters.
 * Counts engine allocations, not driver residency. JSON and pooled bytes are subsets,
 * not additional allocations. No readback, synchronization with the GPU or file IO.
 */
public final class GpuMemoryTimeline implements AutoCloseable {
    public record Sample(long sequence, long nanoTime, long frame, long jsonBytes, long historyBytes,
                         long cachedBytes, long evictions, LumenGpuMemoryTracker.Snapshot allocations) {}

    private static final AtomicReference<GpuMemoryTimeline> ACTIVE = new AtomicReference<>();
    private final AtomicReferenceArray<Sample> ring;
    private final long interval;
    private volatile long latest;
    private long previous;

    private GpuMemoryTimeline(int capacity, int milliseconds) {
        if (capacity < 2 || capacity > 65536 || milliseconds < 100 || milliseconds > 60000)
            throw new IllegalArgumentException("Expected 2..65536 samples at 100..60000 ms intervals");
        ring = new AtomicReferenceArray<>(capacity);
        interval = milliseconds * 1_000_000L;
    }

    /** Replaces any previous subscription. 7200 samples at 1000 ms cover two hours. */
    public static GpuMemoryTimeline start(int capacity, int milliseconds) {
        var timeline = new GpuMemoryTimeline(capacity, milliseconds);
        ACTIVE.set(timeline);
        return timeline;
    }

    public long latest() { return latest; }

    public @Nullable Sample read(long sequence) {
        if (sequence <= 0 || sequence > latest) return null;
        Sample sample = ring.get((int) (sequence % ring.length()));
        return sample != null && sample.sequence == sequence ? sample : null;
    }

    /** Called once by the render budget owner, including quiet frames. */
    public static void captureFrame(long frame, long jsonBytes, long historyBytes) {
        var timeline = ACTIVE.get();
        if (timeline == null) return;
        long now = System.nanoTime();
        if (timeline.latest != 0 && now - timeline.previous < timeline.interval) return;
        timeline.previous = now;
        long sequence = timeline.latest + 1;
        var pool = LumenGpuResourcePool.INSTANCE;
        var sample = new Sample(sequence, now, frame, jsonBytes, historyBytes, pool.pooledBytes(),
                pool.evictionCount(), LumenGpuMemoryTracker.INSTANCE.snapshot());
        timeline.ring.set((int) (sequence % timeline.ring.length()), sample);
        timeline.latest = sequence;
    }

    public static boolean recording() { return ACTIVE.get() != null; }
    @Override public void close() { ACTIVE.compareAndSet(this, null); }
}
