package com.kltyton.lumenfx.client.resource;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.ProfilerFiller;

/** Preserve the vanilla preparation barrier while allowing GPU work to span multiple render tasks. */
abstract class RenderReloadListener<T> implements PreparableReloadListener {
    @Override
    public final CompletableFuture<Void> reload(PreparationBarrier barrier, ResourceManager manager,
                                                ProfilerFiller prepareProfiler, ProfilerFiller applyProfiler,
                                                Executor background, Executor render) {
        var ready = CompletableFuture.supplyAsync(() -> prepare(manager, prepareProfiler), background)
                .thenCompose(barrier::wait);
        return ReloadTicket.apply(ready, render, (prepared, ticket) -> apply(prepared, manager, render, ticket, background));
    }

    protected abstract T prepare(ResourceManager manager, ProfilerFiller profiler);
    protected abstract CompletableFuture<Void> apply(T prepared, ResourceManager manager, Executor render, ReloadTicket ticket,
                                                     Executor background);
}
