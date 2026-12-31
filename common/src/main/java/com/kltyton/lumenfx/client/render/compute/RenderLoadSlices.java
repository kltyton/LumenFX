package com.kltyton.lumenfx.client.render.compute;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

/** Resubmit from outside the current render task. The game executor may otherwise run its own submissions inline. */
final class RenderLoadSlices {
    private RenderLoadSlices() { }

    static CompletableFuture<Void> run(Executor render, BooleanSupplier advance, Runnable install, Runnable release) {
        return run(CompletableFuture.delayedExecutor(1, TimeUnit.MILLISECONDS), render, advance, install, release);
    }

    static CompletableFuture<Void> run(Executor deferred, Executor render, BooleanSupplier advance,
                                       Runnable install, Runnable release) {
        var result = new CompletableFuture<Void>();
        class Slice implements Runnable {
            @Override public void run() {
                try {
                    if (!result.isDone() && !advance.getAsBoolean()) {
                        deferred.execute(() -> {
                            try {
                                render.execute(this);
                            } catch (RuntimeException | Error rejected) {
                                // Never invoke GL destructors from the scheduler if the host has shut down.
                                result.completeExceptionally(rejected);
                            }
                        });
                        return;
                    }
                    if (!result.isDone()) install.run();
                } catch (RuntimeException | Error failure) {
                    try { release.run(); }
                    catch (RuntimeException | Error cleanup) {
                        if (failure != cleanup) failure.addSuppressed(cleanup);
                    }
                    result.completeExceptionally(failure);
                    return;
                }
                try {
                    release.run();
                    result.complete(null);
                } catch (RuntimeException | Error failure) {
                    result.completeExceptionally(failure);
                }
            }
        }
        new Slice().run();
        return result;
    }
}
