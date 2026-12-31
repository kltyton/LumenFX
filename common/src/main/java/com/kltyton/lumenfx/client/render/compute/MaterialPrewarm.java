package com.kltyton.lumenfx.client.render.compute;

import com.kltyton.lumenfx.client.render.diagnostic.PipelinePrewarmTrace;
import com.kltyton.lumenfx.gpu.pipeline.LumenMaterialLinks;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;

/** One renderer generation. Pending driver links are polled only on the render thread. */
public final class MaterialPrewarm {
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final long SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(8);
    private static final int MAX_IN_FLIGHT = 12;
    private static final Runnable LINK_BARRIER = () -> {};
    private final ArrayDeque<Runnable> pending = new ArrayDeque<>();
    private final LinkedHashMap<Object, PendingLink> linking = new LinkedHashMap<>();
    private @Nullable LumenMaterialLinks links;
    private int submitted, shared;
    private final DecalStats decals = new DecalStats(), receivers = new DecalStats();
    private final long generation;
    private final BooleanSupplier current;
    private final Consumer<Runnable> inPrewarm;
    private final LongSupplier clock;
    private final long sliceNanos;
    private int slices, jobs, compiled, failed;
    private long active, longest;
    private boolean started;

    public MaterialPrewarm(long generation, BooleanSupplier current, Consumer<Runnable> inPrewarm) {
        this(generation, current, inPrewarm, System::nanoTime, SLICE_NANOS);
    }

    MaterialPrewarm(long generation, BooleanSupplier current, Consumer<Runnable> inPrewarm,
                    LongSupplier clock, long sliceNanos) {
        this.generation = generation;
        this.current = current;
        this.inPrewarm = inPrewarm;
        this.clock = clock;
        this.sliceNanos = sliceNanos;
    }

    private static final class DecalStats {
        int created, hits, failed, deferred;
        long compile, elapsed;

        void log(long generation, String pass) {
            if (created + hits + failed + deferred == 0) return;
            LOGGER.info("LumenFX pipeline prewarm [{}]: generation={} created={} hits={} failed={} "
                    + "deferred={} compileNs={} elapsedNs={}", pass, generation, created, hits, failed, deferred, compile, elapsed);
        }
    }

    public void decal(boolean depth, int created, int hits, int failed, int deferred, long compileNs, long elapsedNs) {
        var stats = depth ? receivers : decals;
        stats.created += created;
        stats.hits += hits;
        stats.failed += failed;
        stats.deferred += deferred;
        stats.compile += compileNs;
        stats.elapsed += elapsedNs;
        count(created, failed);
    }

    public void add(Runnable job) { pending.addLast(job); }

    /** Decal receivers and opaque variants inspect the cache populated by earlier jobs. */
    public void finishBaseLinks() { pending.addLast(LINK_BARRIER); }

    private record PendingLink(LumenRenderPipeline pipeline, LumenMaterialLinks.Link link,
                               ArrayList<Consumer<LumenRenderPipeline>> ready) {}

    public boolean submit(Object key, LumenRenderPipeline pipeline, Consumer<LumenRenderPipeline> ready) {
        if (links == null) return false;
        var item = linking.get(key);
        if (item == null) {
            item = new PendingLink(pipeline, links.submit(pipeline), new ArrayList<>());
            linking.put(key, item);
            submitted++;
        }
        item.ready.add(ready);
        return true;
    }

    public void sharedLink() { shared++; }

    private void pollLinks(long begin) {
        var iterator = linking.values().iterator();
        while (iterator.hasNext()) {
            var item = iterator.next();
            boolean success = false;
            try {
                if (!item.link.poll()) continue;
                success = true;
            } catch (RuntimeException failure) {
                count(0, 1);
                LOGGER.warn("Failed to link reload pipeline {}, will retry during full prewarm",
                        item.pipeline.getLocation(), failure);
            }
            iterator.remove();
            item.link.close();
            if (success) item.ready.forEach(action -> action.accept(item.pipeline));
            if (clock.getAsLong() - begin >= sliceNanos) break;
        }
    }

    private void closeLinks() {
        if (links == null) return;
        try {
            linking.values().forEach(item -> item.link.close());
        } finally {
            linking.clear();
            links.close();
            links = null;
        }
    }

    public void count(int created, int failures) {
        compiled += created;
        failed += failures;
    }

    public CompletableFuture<Void> run(Executor render) {
        return run(render, null);
    }

    public CompletableFuture<Void> run(Executor render, @Nullable LumenMaterialLinks materialLinks) {
        if (started) throw new IllegalStateException("Material prewarm already submitted");
        started = true;
        links = materialLinks;
        if (pending.isEmpty()) {
            closeLinks();
            return CompletableFuture.completedFuture(null);
        }
        long start = clock.getAsLong();
        var trace = PipelinePrewarmTrace.begin(generation);
        trace.pause();
        return RenderLoadSlices.run(render, () -> {
            if (!current.getAsBoolean()) throw new IllegalStateException("Stale material prewarm generation " + generation);
            long begin = clock.getAsLong();
            trace.resume();
            try {
                inPrewarm.accept(() -> {
                    pollLinks(begin);
                    while (!pending.isEmpty() && linking.size() < MAX_IN_FLIGHT
                            && clock.getAsLong() - begin < sliceNanos) {
                        if (pending.getFirst() == LINK_BARRIER) {
                            if (!linking.isEmpty()) break;
                            pending.removeFirst();
                            closeLinks();
                        } else {
                            pending.removeFirst().run();
                            jobs++;
                        }
                    }
                });
            } finally {
                trace.pause();
            }
            long elapsed = clock.getAsLong() - begin;
            active += elapsed;
            longest = Math.max(longest, elapsed);
            slices++;
            return pending.isEmpty() && linking.isEmpty();
        }, () -> {
            decals.log(generation, "reload_decal");
            receivers.log(generation, "reload_decalDepth");
            LOGGER.info("LumenFX pipeline prewarm [reload_material]: generation={} jobs={} compiled={} "
                        + "failed={} slices={} activeNs={} longestNs={} elapsedNs={} asyncLinks={} sharedLinks={}",
                generation, jobs, compiled, failed, slices, active, longest, clock.getAsLong() - start, submitted, shared);
        }, () -> {
            pending.clear();
            try { closeLinks(); }
            finally { trace.close(); }
        });
    }

    int slices() { return slices; }
    int jobs() { return jobs; }
    long activeNanos() { return active; }
    long longestNanos() { return longest; }
}
