package com.kltyton.lumenfx.api.client.playback;

import java.util.Objects;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.AtomicReference;
import org.jspecify.annotations.Nullable;

/** Optional client-thread replay/export clock. Positions are absolute seconds including sub-frame offsets. */
public final class VfxReplay {
    public record Sample(Object session, double seconds, boolean paused, long seekEpoch) {
        public Sample {
            Objects.requireNonNull(session);
            if (!Double.isFinite(seconds)) throw new IllegalArgumentException("Non-finite replay time");
        }
    }
    @FunctionalInterface
    public interface Source {
        /** Reuse a stable session identity and increment seekEpoch even for short forward seeks. */
        @Nullable Sample current();
    }

    private static final AtomicReference<Source> SOURCE = new AtomicReference<>();
    private static final AtomicLong AUTOMATIC_EPOCH = new AtomicLong();
    private VfxReplay() {}

    /** Notify built-in Flashback and ReplayMod clocks of a seek, even within the current tick.
     * A custom Source owns its own Sample.seekEpoch instead. */
    public static void notifySeek() { AUTOMATIC_EPOCH.incrementAndGet(); }

    public static long automaticEpoch() { return AUTOMATIC_EPOCH.get(); }

    /** A host can override the built-in clock for deterministic export. Close only unregisters its own source. */
    public static AutoCloseable bind(Source source) {
        Objects.requireNonNull(source);
        if (!SOURCE.compareAndSet(null, source)) throw new IllegalStateException("A replay source is already bound");
        return () -> SOURCE.compareAndSet(source, null);
    }

    public static @Nullable Sample current() {
        Source source = SOURCE.get();
        return source == null ? null : source.current();
    }
}
