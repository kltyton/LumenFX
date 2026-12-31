package com.kltyton.lumenfx.client.resource;

import static org.junit.jupiter.api.Assertions.*;

import java.nio.ByteBuffer;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

final class TextureInstallationTest {
    @Test void eachStepReleasesOnlyItsAttemptedCpuEntry() {
        var prepared = new LinkedHashMap<Integer, String>();
        prepared.put(1, "first");
        prepared.put(2, "failed");
        prepared.put(3, "last");
        List<String> uploads = new ArrayList<>();
        var step = TexturePrepareBatch.steps(prepared, (id, texture) -> {
            assertTrue(prepared.containsKey(id));
            uploads.add(texture);
            if (id == 2) throw new IllegalArgumentException(texture);
        });
        assertTrue(step.getAsBoolean());
        assertEquals(List.of(2,3), List.copyOf(prepared.keySet()));
        assertThrows(IllegalArgumentException.class, step::getAsBoolean);
        assertEquals(List.of(3), List.copyOf(prepared.keySet()));
        assertTrue(step.getAsBoolean());
        assertFalse(step.getAsBoolean());
        assertFalse(step.getAsBoolean());
        assertTrue(prepared.isEmpty());
        assertEquals(List.of("first","failed","last"), uploads);
    }

    @Test void noEmptyOrDuplicateVulkanSubmissionsAndNoCarryAcrossHostFrames() {
        var submits = new AtomicInteger();
        var batch = new TextureTransferBatch(submits::incrementAndGet);
        batch.flush();
        assertEquals(0, submits.get());
        ByteBuffer chunk = ByteBuffer.allocate(65536);
        var full = java.util.Collections.nCopies(Math.toIntExact(TextureTransferBatch.LIMIT / chunk.capacity()), chunk);
        batch.beforeUpload(full);
        batch.flush();
        batch.flush();
        assertEquals(1, submits.get());
        batch.beforeUpload(full);
        assertEquals(1, submits.get());
        batch.beforeUpload(List.of(chunk));
        assertEquals(2, submits.get());
        batch.flush();
        assertEquals(3, submits.get());
    }

    @Test void cancellationBeforeAndAfterTheBarrierPreventsInstallation() {
        for (boolean readyFirst : List.of(false, true)) {
            var tasks = new ArrayDeque<Runnable>();
            var ready = new CompletableFuture<String>();
            AtomicInteger starts = new AtomicInteger();
            var reload = ReloadTicket.apply(ready, tasks::add, (value, ticket) -> {
                starts.incrementAndGet();
                return CompletableFuture.completedFuture(null);
            });
            if (readyFirst) ready.complete("known");
            assertTrue(reload.cancel(false));
            if (!readyFirst) ready.complete("known");
            tasks.forEach(Runnable::run);
            assertTrue(reload.isCancelled());
            assertEquals(0, starts.get());
        }
    }

    @Test void aRunningBatchCannotPublishAfterCancellation() {
        var pending = new CompletableFuture<Void>();
        var held = new AtomicReference<ReloadTicket>();
        var reload = ReloadTicket.apply(CompletableFuture.completedFuture(4), Runnable::run,
                (v, ticket) -> { held.set(ticket); return pending; });
        held.get().check();
        assertTrue(reload.cancel(true));
        assertThrows(CancellationException.class, held.get()::check);
        assertThrows(CancellationException.class, held.get()::beginPublication);
        pending.complete(null);
        assertTrue(reload.isCancelled());
    }

    @Test void afterPublicationClaimMaterialWarmupStillBlocksCompletionAndReportsFailure() {
        var warmup = new CompletableFuture<Void>();
        var reload = ReloadTicket.apply(CompletableFuture.completedFuture("prepared"), Runnable::run,
                (v, ticket) -> { ticket.beginPublication(); return warmup; });
        assertFalse(reload.isDone());
        assertFalse(reload.cancel(true));
        var ex = new IllegalArgumentException("material");
        warmup.completeExceptionally(ex);
        assertSame(ex, assertThrows(CompletionException.class, reload::join).getCause());
        assertFalse(reload.isCancelled());
    }

    @Test void cancellationAndPublicationAreMutuallyExclusiveAcrossThreads() throws Exception {
        for (int i = 0; i < 24; i++) {
            var pending = new CompletableFuture<Void>();
            var ref = new AtomicReference<ReloadTicket>();
            var reload = ReloadTicket.apply(CompletableFuture.completedFuture("ok"), Runnable::run,
                    (v, ticket) -> { ref.set(ticket); return pending; });
            var cancel = CompletableFuture.supplyAsync(() -> reload.cancel(false));
            boolean published;
            try { ref.get().beginPublication(); published = true; }
            catch (CancellationException cancelled) { published = false; }
            assertNotEquals(published, cancel.get());
            pending.complete(null);
            assertEquals(!published, reload.isCancelled());
            assertTrue(reload.isDone());
        }
    }

    @Test void rejectedExecutorOrFailedPreparationStillCompletesTheReloadExceptionally() {
        var rejected = ReloadTicket.apply(CompletableFuture.completedFuture("ok"),
                task -> { throw new RejectedExecutionException("rejected"); },
                (value, ticket) -> { throw new AssertionError(); });
        assertInstanceOf(RejectedExecutionException.class, assertThrows(CompletionException.class, rejected::join).getCause());
        var failure = new IllegalArgumentException("decode");
        var failed = ReloadTicket.apply(CompletableFuture.failedFuture(failure), Runnable::run,
                (value, ticket) -> { throw new AssertionError(); });
        assertSame(failure, assertThrows(CompletionException.class, failed::join).getCause());
    }
}
