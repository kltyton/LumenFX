package com.kltyton.lumenfx.client.render.compute;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.Executor;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.Supplier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class RenderUploadBatchTest {
    private static final long MS = 1_000_000;
    private final LinkedBlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    private final Thread owner = Thread.currentThread();
    private final List<String> log = new ArrayList<>();
    private long frame;
    private long time;
    private int visible = 91;

    private final class Probe extends RenderUploadBatch<String> {
        private int made;
        private final int total;
        private boolean cancel;
        private int closes;
        private int releases;
        private String fail = "";
        private Runnable stepHook = () -> { };
        private long cost = 3 * MS;

        Probe(boolean sliced, int total) {
            super(sliced, () -> frame, () -> time, 5 * MS);
            this.total = total;
        }

        private void event(String action) {
            assertSame(owner, Thread.currentThread());
            log.add(action);
            if (fail.contains("[" + action + "]")) throw new IllegalArgumentException(action);
        }

        private String make() {
            event("create");
            return "new";
        }

        @Override protected void checkCurrent() {
            if (cancel) throw new CancellationException("cancelled");
        }

        @Override protected void begin() { event("begin"); }
        @Override protected boolean next() {
            if (total == 0) return true;
            time += cost;
            stepHook.run();
            assertEquals(0, releases, "Never release while the driver owns the upload.");
            event("upload" + ++made);
            return made == total;
        }
        @Override protected void flush() { event("flush"); }
        @Override protected void publish(String candidate) {
            event("commit");
            RenderUploadBatch.cancelPending();
            assertEquals(total, made);
            assertEquals(0, closes);
            assertEquals("new", candidate);
            visible = made;
        }
        @Override protected void release() { releases++; event("release"); }
        @Override protected void closeCandidate(String candidate) { closes++; event("close"); }

        CompletableFuture<Void> start(Executor executor) {
            return run(executor, ready -> {
                ready.accept(this::make);
                return CompletableFuture.completedFuture(null);
            });
        }
        CompletableFuture<Void> start() { return start(render::add); }
    }

    private static Executor rejecting(CountDownLatch armed) {
        return task -> {
            try { assertTrue(armed.await(3, TimeUnit.SECONDS)); }
            catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new AssertionError(interrupted);
            }
            throw new RejectedExecutionException("host closed");
        };
    }

    private void turn() throws Exception {
        Runnable r = render.poll(3, TimeUnit.SECONDS);
        assertNotNull(r, "No render continuation");
        r.run();
    }

    @AfterEach void finish() { RenderUploadBatch.cancelPending(); }

    @Test void onlyPublishCompleteBatchAndWaitForActualFrame() throws Exception {
        Probe batch = new Probe(true, 5);
        var future = batch.start();
        assertEquals(List.of("create","begin","upload1","upload2","flush"), log);
        assertFalse(future.isDone());
        assertEquals(91, visible);
        turn();
        assertEquals(2, batch.made);
        frame++;
        turn();
        assertEquals(4, batch.made);
        assertEquals(91, visible);
        frame++;
        turn();
        future.join();
        assertEquals(5, visible);
        assertEquals(List.of("create","begin","upload1","upload2","flush","upload3","upload4","flush",
                "upload5","commit","release","close"), log);
        assertThrows(IllegalStateException.class, batch::start);
    }

    @Test void noFramesCannotDeadlockAHostThatOnlyPumpsRenderTasks() throws Exception {
        Probe batch = new Probe(true, 3);
        var future = batch.start();
        time += 20 * MS - 1;
        turn();
        assertEquals(91, visible);
        time++;
        turn();
        assertTrue(future.isDone());
        assertEquals(3, visible);
    }

    @Test void singleSlowTextureIsNeverSplit() throws Exception {
        Probe batch = new Probe(true, 2);
        batch.cost = 117 * MS;
        var future = batch.start();
        assertEquals(1, batch.made);
        assertEquals(91, visible);
        frame++;
        turn();
        future.join();
        assertEquals(2, visible);
    }

    @Test void legacyAndEmptyHostsDoNotSubmitExtraTasks() {
        var legacy = new Probe(false, 19);
        legacy.start(task -> fail("scheduled legacy continuation")).join();
        assertEquals(19, visible);
        assertFalse(log.contains("flush"));
        new Probe(true, 0).start(task -> fail("scheduled empty continuation")).join();
        assertEquals(0, visible);
    }

    @Test void cancelDuringYieldNeverCommitsOrTouchesRemainingEntries() throws Exception {
        Probe batch = new Probe(true, 5);
        var f = batch.start();
        batch.cancel = true;
        frame++;
        turn();
        assertTrue(f.isCompletedExceptionally());
        assertEquals(2, batch.made);
        assertEquals(1, batch.releases);
        assertEquals(1, batch.closes);
        assertEquals(91, visible);
    }

    @Test void shutdownReenteredFromUploadDefersDestructionUntilReturn() {
        Probe batch = new Probe(true, 3);
        batch.stepHook = RenderUploadBatch::cancelPending;
        var f = batch.start();
        assertTrue(f.isCompletedExceptionally());
        assertEquals(91, visible);
        assertEquals(List.of("create","begin","upload1","release","close"), log);
    }

    @Test void oldContinuationCannotAbortOrCommitOverItsSuccessor() throws Exception {
        Probe old = new Probe(true, 6);
        var oldFuture = old.start();
        Probe next = new Probe(true, 3);
        var nextFuture = next.start();
        assertEquals(1, old.closes);
        frame++;
        turn();
        turn();
        nextFuture.join();
        assertTrue(oldFuture.isCompletedExceptionally());
        assertEquals(1, old.closes);
        assertEquals(1, next.closes);
        assertEquals(3, visible);
    }

    @Test void supersededGlLinkDoesNotCreateResourcesAfterReplacement() {
        Probe old = new Probe(true, 7);
        CompletableFuture<Void> links = new CompletableFuture<>();
        CompletableFuture<Consumer<Supplier<String>>> callback = new CompletableFuture<>();
        var f = old.run(render::add, ready -> { callback.complete(ready); return links; });
        new Probe(true, 1).start().join();
        assertThrows(CancellationException.class, () -> callback.join().accept(old::make));
        links.complete(null);
        assertTrue(f.isCompletedExceptionally());
        assertEquals(1, old.releases);
        assertEquals(0, old.closes);
        assertEquals(1, visible);
    }

    @Test void setupUploadFlushAndCommitFailureCloseEachOwnerOnce() {
        for (String stage : List.of("begin", "upload1", "flush", "commit")) {
            Probe batch = new Probe(true, stage.equals("commit") ? 1 : 3);
            batch.fail = "[" + stage + "]";
            var error = assertThrows(CompletionException.class, () -> batch.start().join());
            assertEquals(stage, error.getCause().getMessage());
            assertEquals(1, batch.closes);
            assertEquals(1, batch.releases);
            assertEquals(91, visible);
        }
    }

    @Test void failingCleanupDoesNotHideInitialUploadExceptionOrLeakCandidate() {
        Probe batch = new Probe(true, 5);
        batch.fail = "[upload1][release][close]";
        var ex = assertThrows(CompletionException.class, () -> batch.start().join()).getCause();
        assertEquals("upload1", ex.getMessage());
        assertEquals("release", ex.getSuppressed()[0].getMessage());
        assertEquals("close", ex.getSuppressed()[0].getSuppressed()[0].getMessage());
        assertEquals(1, batch.closes);
        assertEquals(1, batch.releases);
    }

    @Test void schedulerRejectionLeavesGpuCleanupOnTheRenderThread() {
        Probe batch = new Probe(true, 5);
        var armed = new CountDownLatch(1);
        var future = batch.start(rejecting(armed));
        armed.countDown();
        var ex = assertThrows(CompletionException.class, () -> future.orTimeout(3, TimeUnit.SECONDS).join());
        assertInstanceOf(RejectedExecutionException.class, ex.getCause());
        assertEquals(0, batch.closes);
        RenderUploadBatch.onFrame();
        RenderUploadBatch.onFrame();
        assertEquals(1, batch.closes);
        assertEquals(1, batch.releases);
        assertEquals(91, visible);
    }

    @Test void shaderProgramClaimOccursBeforeReleaseAndFirstUploadOccursAfterRelease() throws Exception {
        Probe batch = new Probe(true, 1);
        var f = batch.run(render::add, ready -> batch.prepareSlices(render::add, () -> {
            log.add("link");
            return frame > 0;
        }, () -> ready.accept(batch::make), () -> log.add("closeLinks")));
        assertEquals(List.of("link"), log);
        frame++;
        turn();
        f.join();
        assertEquals(List.of("link","link","create","closeLinks","begin","upload1","commit","release","close"), log);
    }

    @Test void cancellationAtGlBoundaryStopsFurtherDriverWorkAndClosesExistingLinks() throws Exception {
        Probe batch = new Probe(true, 1);
        var f = batch.run(render::add, ready -> batch.prepareSlices(render::add,
                () -> { log.add("link"); return false; },
                () -> fail("No shader bundle should be claimed"), () -> log.add("closeLinks")));
        batch.cancel = true;
        turn();
        assertTrue(f.isCompletedExceptionally());
        assertEquals(List.of("link","closeLinks","release"), log);
        assertEquals(91, visible);
    }

    @Test void reentrantShutdownWhileLinkingCannotFreeObjectsUsedByTheDriver() {
        Probe batch = new Probe(true, 1);
        var f = batch.run(render::add, ready -> batch.prepareSlices(render::add, () -> {
            log.add("linkStart");
            RenderUploadBatch.cancelPending();
            log.add("linkEnd");
            return true;
        }, () -> fail("No late claim"), () -> log.add("closeLinks")));
        assertTrue(f.isCompletedExceptionally());
        assertEquals(List.of("linkStart","linkEnd","closeLinks","release"), log);
    }

    @Test void glShutdownClosesLinksWithoutWaitingForAnotherTaskAndNeverDoubleReleases() throws Exception {
        Probe batch = new Probe(true, 1);
        var f = batch.run(render::add, ready -> batch.prepareSlices(render::add,
                () -> false, () -> fail("cancelled"), () -> log.add("closeLinks")));
        RenderUploadBatch.cancelPending();
        assertEquals(List.of("closeLinks","release"), log);
        turn();
        assertTrue(f.isCompletedExceptionally());
        assertEquals(List.of("closeLinks","release"), log);
    }

    @Test void glSchedulerRejectionOnlyReleasesOnNextOwnerFrame() {
        Probe batch = new Probe(true, 1);
        var armed = new CountDownLatch(1);
        var f = batch.run(render::add, ready -> batch.prepareSlices(
                rejecting(armed), () -> false, () -> fail("cancelled"),
                () -> { assertSame(owner, Thread.currentThread()); log.add("closeLinks"); }));
        armed.countDown();
        var ex = assertThrows(CompletionException.class, () -> f.orTimeout(3, TimeUnit.SECONDS).join());
        assertInstanceOf(RejectedExecutionException.class, ex.getCause());
        assertTrue(log.isEmpty());
        RenderUploadBatch.onFrame();
        assertEquals(List.of("closeLinks","release"), log);
    }

    @Test void failedGlReleaseAfterClaimClosesCandidateWithoutStartingUploads() {
        Probe batch = new Probe(true, 1);
        var f = batch.run(render::add, ready -> batch.prepareSlices(render::add,
                () -> true, () -> ready.accept(batch::make), () -> { throw new IllegalStateException("driver"); }));
        var error = assertThrows(CompletionException.class, f::join);
        assertEquals("driver", error.getCause().getMessage());
        assertEquals(List.of("create", "release", "close"), log);
        assertEquals(91, visible);
    }

    @Test void cancellationDuringLastAtomicUploadCannotWinPublication() {
        Probe batch = new Probe(true, 1);
        batch.stepHook = () -> batch.cancel = true;
        var future = batch.start();
        assertTrue(future.isCompletedExceptionally());
        assertEquals(List.of("create","begin","upload1","release","close"), log);
        assertEquals(91, visible);
    }
}
