package com.kltyton.lumenfx.client.resource;

import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

/**
 * CompletableFuture.thenCompose does not propagate cancellation to a running child.
 * A cancelled reload may finish preparing or close its candidate, but cannot start publication.
 */
final class ReloadTicket extends CompletableFuture<Void> {
    private static final int OPEN = 0, CANCELLED = 1, PUBLISHING = 2, FINISHED = 3;
    private final AtomicInteger phase = new AtomicInteger(OPEN);

    static <T> CompletableFuture<Void> apply(CompletableFuture<T> ready, Executor render,
            BiFunction<T, ReloadTicket, CompletableFuture<Void>> start) {
        var ticket = new ReloadTicket();
        ready.thenComposeAsync(value -> {
            ticket.check();
            return start.apply(value, ticket);
        }, render).whenComplete((ignored, failure) -> {
            if (ticket.phase.compareAndSet(OPEN, FINISHED) || ticket.phase.compareAndSet(PUBLISHING, FINISHED)) {
                if (failure == null) ticket.complete(null);
                else ticket.completeExceptionally(failure);
            }
        });
        return ticket;
    }

    @Override public boolean cancel(boolean interrupt) {
        if (phase.compareAndSet(OPEN, CANCELLED)) return super.cancel(false);
        return phase.get() == CANCELLED;
    }

    void check() {
        if (phase.get() != OPEN) throw new CancellationException("Effect reload no longer active");
    }

    void beginPublication() {
        if (!phase.compareAndSet(OPEN, PUBLISHING))
            throw new CancellationException("Effect reload cancelled before publication");
    }
}
