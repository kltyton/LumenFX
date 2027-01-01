package com.kltyton.lumenfx.api.client.physics;

import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuSimulationEngine;
import java.util.concurrent.atomic.AtomicReferenceArray;
import org.jspecify.annotations.Nullable;

/**
 * Opt-in bounded capture of normal JSON rendering submissions. No particle readback, GPU
 * fence or file IO. Each sequence represents a submission, not a display refresh.
 * Times are host nanoseconds. Capacity is allocated buffer storage, not resident VRAM.
 */
public final class GpuPhysicsTrace {
    private GpuPhysicsTrace() {}

    public record Sample(long sequence, long startedNanos, long recordingNanos, long worldScanNanos,
                         int emitters, int rejected, @Nullable String firstRejection, int reservedSlots,
                         int solverBudgetUsed, int solverNodes, int dispatches, long workgroups, int drawBatches,
                         int worldScans, int sharedWindows, int boxes, boolean truncated,
                         long stagingUploadBytes, long jsonBufferBytes, long trackedBytes, long trackedPeak,
                         float birthScale) {}

    /** A single render writer publishes immutable values. Readers may run asynchronously. */
    public static final class Capture implements AutoCloseable {
        private final AtomicReferenceArray<Sample> samples;
        private volatile long latest;

        private Capture(int capacity) {
            if (capacity < 2 || capacity > 65536) throw new IllegalArgumentException("Capture size outside 2..65536");
            samples = new AtomicReferenceArray<>(capacity);
        }

        public int capacity() { return samples.length(); }
        public long latest() { return latest; }

        /** Returns null for overwritten, invalid, or not yet published sequence numbers. */
        public @Nullable Sample read(long sequence) {
            if (sequence <= 0 || sequence > latest) return null;
            Sample value = samples.get((int) (sequence % capacity()));
            return value != null && value.sequence() == sequence ? value : null;
        }

        @Override public void close() { JsonGpuSimulationEngine.stopCapture(this); }
    }

    /** Start one global capture. Closing a superseded capture cannot stop its replacement. */
    public static Capture start(int capacity) {
        var capture = new Capture(capacity);
        JsonGpuSimulationEngine.startCapture(capture, sample -> {
            capture.samples.set((int) (sample.sequence() % capacity), sample);
            capture.latest = sample.sequence();
        });
        return capture;
    }
}
