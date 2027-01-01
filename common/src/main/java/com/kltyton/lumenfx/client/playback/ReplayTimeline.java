package com.kltyton.lumenfx.client.playback;

import com.kltyton.lumenfx.api.client.playback.VfxReplay.Sample;
import org.jspecify.annotations.Nullable;

/** One per engine. Never synthesize elapsed time while the playhead is stationary. */
public final class ReplayTimeline {
    private static final double FORWARD_CUT_SECONDS = 1.0;
    private static final double EPSILON = 1e-7;
    private @Nullable Sample previous;

    /** True at an epoch boundary. A paused scrub is a seek even if the position changes by one frame. */
    public boolean advance(@Nullable Sample next) {
        Sample last = previous;
        previous = next;
        if (last == null || next == null) return last != next;
        double step = next.seconds() - last.seconds();
        return last.session() != next.session() || last.seekEpoch() != next.seekEpoch()
                || step < -EPSILON || step > FORWARD_CUT_SECONDS
                || (last.paused() && next.paused() && Math.abs(step) > EPSILON);
    }

    public boolean active() { return previous != null; }
    public double position(double gameTime) { return previous == null ? gameTime : previous.seconds(); }
    public void clear() { previous = null; }
}
