package com.kltyton.lumenfx.client.resource;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import net.minecraft.server.packs.resources.PreparableReloadListener;
import net.minecraft.server.packs.resources.ResourceManager;
import net.minecraft.util.profiling.Profiler;
import net.minecraft.util.profiling.ProfilerFiller;

/** Preserve the vanilla preparation barrier while allowing GPU work to span multiple render tasks. */
abstract class RenderReloadListener<T> implements PreparableReloadListener {
    @Override
    public final CompletableFuture<Void> reload(SharedState state, Executor background,
                                                PreparationBarrier barrier, Executor render) {
        ResourceManager manager = state.resourceManager();
        var ready = CompletableFuture.supplyAsync(() -> prepare(manager, Profiler.get()), background)
                .thenCompose(barrier::wait);
        return ReloadTicket.apply(ready, render, (prepared, ticket) -> apply(prepared, manager, render, ticket, background));
    }

    protected abstract T prepare(ResourceManager manager, ProfilerFiller profiler);
    protected abstract CompletableFuture<Void> apply(T prepared, ResourceManager manager, Executor render, ReloadTicket ticket,
                                                     Executor background);
}
