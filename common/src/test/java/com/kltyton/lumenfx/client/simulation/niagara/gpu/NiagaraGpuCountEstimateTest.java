package com.kltyton.lumenfx.client.simulation.niagara.gpu;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.client.render.niagara.gpu.NiagaraGpuCountReadback.Sample;
import org.junit.jupiter.api.Test;

final class NiagaraGpuCountEstimateTest {
    @Test
    void preservesDelayedBufferCountSeparatelyFromCurrentEstimate() {
        var tracker = new NiagaraGpuCountEstimate();
        tracker.advance(16, 0, 100, 32, false);
        var sample = new Sample(tracker.beginReadback(), 9);
        tracker.advance(2, 3, 100, 32, false);
        assertNull(tracker.lastAccepted());
        tracker.accept(sample);
        assertSame(sample, tracker.lastAccepted());
        assertEquals(14, tracker.current());
        assertEquals(21, tracker.maximumSeen());
        assertEquals(32, tracker.allocationHighWater());
        tracker.accept(sample);
        assertEquals(14, tracker.current());
    }

    @Test
    void rejectsUnknownCancelledAndInvalidResponsesAndPreservesMeasuredZero() {
        var tracker = new NiagaraGpuCountEstimate();
        tracker.advance(5, 0, 100, 0, true);
        tracker.accept(new Sample(-1, 0));
        long cancelled = tracker.beginReadback();
        tracker.cancelReadback(cancelled);
        tracker.accept(new Sample(cancelled, 4));
        tracker.accept(new Sample(tracker.beginReadback(), -1));
        tracker.accept(new Sample(tracker.beginReadback(), 6));
        assertNull(tracker.lastAccepted());
        assertEquals(5, tracker.current());
        var zero = new Sample(tracker.beginReadback(), 0);
        tracker.accept(new Sample(cancelled, 2));
        tracker.accept(zero);
        assertSame(zero, tracker.lastAccepted());
        assertEquals(0, tracker.current());
        tracker.accept(new Sample(tracker.beginReadback(), 1));
        assertSame(zero, tracker.lastAccepted());
    }

    @Test
    void resetAndTrackerReuseCannotInheritPendingOrAcceptedReadbacks() {
        var tracker = new NiagaraGpuCountEstimate();
        tracker.advance(8, 0, 100, 0, true);
        tracker.accept(new Sample(tracker.beginReadback(), 6));
        long old = tracker.beginReadback();
        tracker.reset();
        assertNull(tracker.lastAccepted());
        tracker.advance(4, 0, 100, 0, true);
        long current = tracker.beginReadback();
        assertTrue(current > old);
        tracker.accept(new Sample(old, 3));
        assertNull(tracker.lastAccepted());
        assertEquals(4, tracker.current());
        var valid = new Sample(current, 2);
        tracker.accept(valid);
        assertSame(valid, tracker.lastAccepted());
        assertEquals(2, tracker.current());
    }

    @Test
    void otherDatasetOwnersNeverPublishPriorGpuSamples() {
        var tracker = new NiagaraGpuCountEstimate();
        tracker.advance(8, 0, 100, 0, true);
        tracker.accept(new Sample(tracker.beginReadback(), 6));
        var snapshot = tracker.renderSnapshot();
        assertEquals(6, snapshot.current());
        assertNull(snapshot.lastAccepted());
        tracker.cpuCount(7);
        assertNull(tracker.lastAccepted());
        tracker.accept(new Sample(tracker.beginReadback(), 4));
        tracker.generationEstimate(2);
        assertNull(tracker.lastAccepted());
        assertEquals(2, tracker.current());
    }
}
