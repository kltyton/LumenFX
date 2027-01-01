package com.kltyton.lumenfx.api.client.timeline;

import com.kltyton.lumenfx.api.client.EffectHandle;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/**
 * Fixed-step, client-owned playback clock for external effect controllers. Ticks are integral,
 * delays run once, and loops replay the same seeded cues. Snapshots include pending substeps,
 * not world state or GPU memory. Seek/sample have no callbacks or physics side effects.
 */
public final class EffectTimeline {
    public record Clip(int hz, int delay, int length, int loops, int maxSubsteps, long seed) {
        public Clip {
            if (hz < 1 || hz > 1000 || delay < 0 || length < 1 || loops < 0
                    || maxSubsteps < 1 || maxSubsteps > 256)
                throw new IllegalArgumentException("Invalid clip (zero loops means infinite playback)");
        }

        long end() { return loops == 0 ? Long.MAX_VALUE : delay + (long) length * loops; }
    }

    public record Cue(int tick, String key) {
        public Cue {
            if (tick < 0 || key.isBlank() || key.length() > 256) throw new IllegalArgumentException("Invalid cue");
        }
    }

    public record Frame(long tick, long loop, int localTick, double seconds, long seed, List<Cue> cues) {
        public Frame { cues = List.copyOf(cues); }

        public int publish(EffectLinks links, EffectHandle source, int priority) {
            int count = 0;
            for (Cue cue : cues) {
                var event = new EffectLinks.Event(source, EffectLinks.Kind.TIMER, cue.key,
                        source.input().pose().position(), seconds, seed);
                if (links.post(event, priority)) count++;
            }
            return count;
        }
    }

    public record State(Clip clip, long nextTick, double pendingTicks, double scale, boolean paused) {
        public State {
            checkScale(scale);
            if (nextTick < 0 || nextTick > clip.end() || !Double.isFinite(pendingTicks)
                    || pendingTicks < 0 || pendingTicks > 0x1.0p52)
                throw new IllegalArgumentException("Invalid timeline state");
        }
    }

    private final Clip clip;
    private final Map<Integer, List<Cue>> cues;
    private long cursor;
    private double pending, scale = 1;
    private boolean paused, advancing;

    public EffectTimeline(Clip clip, List<Cue> cues) {
        this.clip = Objects.requireNonNull(clip);
        if (cues.size() > 4096 || cues.stream().anyMatch(c -> c.tick >= clip.length))
            throw new IllegalArgumentException("Too many cues or cue outside clip");
        this.cues = cues.stream().collect(Collectors.groupingBy(Cue::tick, Collectors.toUnmodifiableList()));
    }

    public State snapshot() { return new State(clip, cursor, pending, scale, paused); }

    public void restore(State state) {
        if (advancing) throw new IllegalStateException("Cannot seek from a frame callback");
        if (!clip.equals(state.clip)) throw new IllegalArgumentException("Snapshot belongs to another clip");
        cursor = state.nextTick;
        pending = state.pendingTicks;
        scale = state.scale;
        paused = state.paused;
    }

    public void seek(long tick) { restore(new State(clip, tick, 0, scale, paused)); }
    public void pause(boolean value) { paused = value; }
    public void scale(double value) { checkScale(value); scale = value; }
    public boolean finished() { return cursor == clip.end(); }

    public Optional<Frame> sample(long tick) {
        if (tick < clip.delay || tick >= clip.end()) return Optional.empty();
        long time = tick - clip.delay;
        int local = (int) (time % clip.length);
        return Optional.of(new Frame(tick, time / clip.length, local, (double) local / clip.hz,
                clip.seed + local, cues.getOrDefault(local, List.of())));
    }

    /** Single manual step, even while paused. Returns false at the end. Delay consumes a step. */
    public boolean step(Consumer<Frame> callback) {
        Objects.requireNonNull(callback);
        if (advancing) throw new IllegalStateException("Recursive timeline advance");
        if (finished()) return false;
        advancing = true;
        try {
            sample(cursor++).ifPresent(callback);
            if (finished()) pending = 0;
            return true;
        } finally { advancing = false; }
    }

    /** Returns consumed steps including delay. Excess elapsed time carries to the next call. */
    public int advance(double elapsedSeconds, double globalScale, Consumer<Frame> callback) {
        Objects.requireNonNull(callback);
        if (advancing) throw new IllegalStateException("Recursive timeline advance");
        checkScale(globalScale);
        if (!(elapsedSeconds >= 0 && elapsedSeconds <= 3600)) throw new IllegalArgumentException("Invalid frame interval");
        if (finished() || paused || scale == 0 || globalScale == 0) return 0;
        double next = pending + elapsedSeconds * clip.hz * globalScale * scale;
        if (next > 0x1.0p52) throw new IllegalStateException("Timeline backlog too large");
        pending = next;
        int steps = 0;
        while (pending >= 1 && steps < clip.maxSubsteps && !paused && scale > 0 && !finished()) {
            pending--;
            step(callback);
            steps++;
        }
        return steps;
    }

    private static void checkScale(double value) {
        if (!(value >= 0 && value <= 64)) throw new IllegalArgumentException("Invalid time scale");
    }
}
