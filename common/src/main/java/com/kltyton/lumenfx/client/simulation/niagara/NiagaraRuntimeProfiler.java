package com.kltyton.lumenfx.client.simulation.niagara;

import com.mojang.logging.LogUtils;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;

/**
 * Opt-in per-site timing and reuse-boundary counter for Niagara runtime hot paths.
 * Disabled by default; enabled only via {@code -Dlumenfx.profile.niagara=true}.
 */
public final class NiagaraRuntimeProfiler {
    public static final boolean ENABLED = Boolean.getBoolean("lumenfx.profile.niagara");
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final ConcurrentHashMap<String, Bucket> BUCKETS = new ConcurrentHashMap<>();

    private static final class Bucket {
        final String site;
        final String emitter;
        final String cacheKey;
        final AtomicLong calls = new AtomicLong();
        final AtomicLong hits = new AtomicLong();
        final AtomicLong misses = new AtomicLong();
        final AtomicLong totalNanos = new AtomicLong();
        final AtomicLong maxNanos = new AtomicLong();

        Bucket(String site, String emitter, String cacheKey) {
            this.site = site;
            this.emitter = emitter;
            this.cacheKey = cacheKey;
        }

        void record(long elapsedNanos, boolean hit) {
            calls.incrementAndGet();
            if (hit) hits.incrementAndGet();
            else misses.incrementAndGet();
            totalNanos.addAndGet(elapsedNanos);
            maxNanos.accumulateAndGet(elapsedNanos, Math::max);
        }
    }

    private NiagaraRuntimeProfiler() { }

    public static long begin() {
        return ENABLED ? System.nanoTime() : 0L;
    }

    public static void record(String site, String emitter, String cacheKey, long startNanos, boolean hit) {
        if (!ENABLED) return;
        long elapsed = Math.max(0L, System.nanoTime() - startNanos);
        String key = site + "|" + emitter + "|" + cacheKey;
        BUCKETS.computeIfAbsent(key, ignored -> new Bucket(site, emitter, cacheKey)).record(elapsed, hit);
        if (elapsed >= 500_000L) {
            LOGGER.info("LumenFX niagara_profile [{}]: emitter={} key={} hit={} elapsedMs={}",
                    site, emitter, cacheKey, hit, String.format(Locale.ROOT, "%.3f", elapsed / 1_000_000.0));
        }
    }

    public static void recordEvent(String site, String emitter, String detail, long elapsedNanos, boolean hit) {
        if (!ENABLED) return;
        String key = site + "|" + emitter + "|" + detail;
        BUCKETS.computeIfAbsent(key, ignored -> new Bucket(site, emitter, detail)).record(elapsedNanos, hit);
        LOGGER.info("LumenFX niagara_profile [{}]: emitter={} detail={} hit={} elapsedMs={}",
                site, emitter, detail, hit, String.format(Locale.ROOT, "%.3f", elapsedNanos / 1_000_000.0));
    }

    public static void dumpSummary(String reason) {
        if (!ENABLED || BUCKETS.isEmpty()) return;
        Map<String, Bucket> snapshot = new LinkedHashMap<>(BUCKETS);
        for (var b : snapshot.values()) {
            LOGGER.info("LumenFX niagara_profile_summary [{}]: site={} emitter={} key={} calls={} hits={} misses={} totalMs={} maxMs={}",
                    reason, b.site, b.emitter, b.cacheKey,
                    b.calls.get(), b.hits.get(), b.misses.get(),
                    String.format(Locale.ROOT, "%.3f", b.totalNanos.get() / 1_000_000.0),
                    String.format(Locale.ROOT, "%.3f", b.maxNanos.get() / 1_000_000.0));
        }
    }

    public static void reset() {
        BUCKETS.clear();
    }
}
