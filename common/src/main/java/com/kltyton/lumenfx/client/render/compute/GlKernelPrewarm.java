package com.kltyton.lumenfx.client.render.compute;

import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/** One resource generation. All GL handles, including unclaimed links, belong to the render thread. */
public final class GlKernelPrewarm implements AutoCloseable {
    private static final int MAX_IN_FLIGHT = 8;
    private static final long SLICE_NANOS = TimeUnit.MILLISECONDS.toNanos(3);
    private final List<ShaderProgram> sources;
    private final ArrayDeque<Job> pending = new ArrayDeque<>();
    private final IdentityHashMap<ShaderProgram, ArrayDeque<GlProgramLink>> ready = new IdentityHashMap<>();
    private final boolean poll = GlProgramLink.canPoll();
    private int next;
    private int completed;
    private int slices;
    private long longest;
    private final long start = System.nanoTime();

    private record Job(ShaderProgram source, GlProgramLink link) { }

    private GlKernelPrewarm(List<ShaderProgram> sources) {
        this.sources = List.copyOf(sources);
    }

    public static CompletableFuture<Void> run(List<ShaderProgram> sources, Executor render,
                                               Consumer<GlKernelPrewarm> install) {
        return run(sources, render, install, null);
    }

    public static CompletableFuture<Void> run(List<ShaderProgram> sources, Executor render,
                                              Consumer<GlKernelPrewarm> install,
                                              @Nullable RenderUploadBatch<?> owner) {
        LumenGpu.assertOnRenderThread();
        var batch = new GlKernelPrewarm(sources);
        Runnable ready = () -> {
            LogUtils.getLogger().info("GL compute prewarm linked {} programs in {} slices, polling={}, total={} ms, longest slice={} ms",
                    batch.completed, batch.slices, batch.poll, (System.nanoTime() - batch.start) / 1_000_000,
                    batch.longest / 1_000_000);
            install.accept(batch);
        };
        return owner == null
                ? RenderLoadSlices.run(render, batch::advance, ready, batch::close)
                : owner.prepareSlices(render, batch::advance, ready, batch::close);
    }

    private boolean advance() {
        LumenGpu.assertOnRenderThread();
        long begin = System.nanoTime();
        if (next == 0 && poll && sources.size() > 1) GlProgramLink.prepareParallelCompiler();
        int limit = poll ? MAX_IN_FLIGHT : 1;
        while (next < sources.size() && pending.size() < limit) {
            ShaderProgram source = sources.get(next++);
            GlComputeKernel.verifyCapabilities(source);
            pending.addLast(new Job(source, new GlProgramLink(source)));
            if (System.nanoTime() - begin >= SLICE_NANOS) break;
        }
        // Poll each job at most once per slice. Leave slow requests pending without blocking faster ones.
        for (int remaining = pending.size(); remaining > 0 && System.nanoTime() - begin < SLICE_NANOS; remaining--) {
            var job = pending.getFirst();
            if (job.link().advance(poll)) {
                ready.computeIfAbsent(job.source(), ignored -> new ArrayDeque<>()).addLast(job.link());
                completed++;
                pending.removeFirst();
            } else {
                pending.addLast(pending.removeFirst());
            }
        }
        longest = Math.max(longest, System.nanoTime() - begin);
        slices++;
        return completed == sources.size();
    }

    /** Duplicate references represent distinct owned kernels, even when stage maps are iterated in a different order. */
    public ComputeKernel take(ShaderProgram source) {
        LumenGpu.assertOnRenderThread();
        var programs = ready.get(source);
        if (programs == null || programs.isEmpty()) {
            throw new IllegalStateException("Unprepared GL stage: " + source.name());
        }
        try (GlProgramLink link = programs.removeFirst()) {
            return new GlComputeKernel(source, link);
        }
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        pending.forEach(job -> job.link().close());
        pending.clear();
        ready.values().forEach(links -> links.forEach(GlProgramLink::close));
        ready.clear();
    }
}
