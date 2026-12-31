package com.kltyton.lumenfx.client.render.compute;

import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenMaterialLinks;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

final class MaterialPrewarmTest {
    private final LinkedBlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    private final Thread owner = Thread.currentThread();
    private final AtomicLong clock = new AtomicLong();
    private final AtomicBoolean current = new AtomicBoolean(true);
    private boolean inPrewarm;

    private MaterialPrewarm batch(long budget) {
        return new MaterialPrewarm(51, current::get, work -> {
            assertSame(owner, Thread.currentThread());
            assertFalse(inPrewarm);
            inPrewarm = true;
            try { work.run(); }
            finally { inPrewarm = false; }
        }, clock::get, budget);
    }

    private void take() throws InterruptedException {
        Runnable next = render.poll(5, TimeUnit.SECONDS);
        assertNotNull(next);
        next.run();
        assertFalse(inPrewarm);
    }

    private static final LumenRenderPipeline PIPELINE = LumenRenderPipeline.builder()
            .withLocation("test:particle").withVertexShader("test:v").withFragmentShader("test:f")
            .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
            .withColorTargetState(LumenColorTargetState.DEFAULT).build();

    private static final class Driver implements LumenMaterialLinks {
        int submitted, closed;
        boolean complete, fail, released;
        @Override public Link submit(LumenRenderPipeline pipeline) {
            submitted++;
            return new Link() {
                @Override public boolean poll() {
                    if (fail) throw new IllegalStateException("invalid link");
                    return complete;
                }
                @Override public void close() { closed++; }
            };
        }
        @Override public void close() { released = true; }
    }

    @Test void duplicateLinksShareOneCompletionBeforeReceivers() throws Exception {
        var batch = batch(8);
        var driver = new Driver();
        var ready = new ArrayList<LumenRenderPipeline>();
        batch.add(() -> assertTrue(batch.submit("a", PIPELINE, ready::add)));
        batch.add(() -> assertTrue(batch.submit("a", PIPELINE, ready::add)));
        batch.finishBaseLinks();
        batch.add(() -> {
            assertEquals(List.of(PIPELINE, PIPELINE), ready);
            assertTrue(driver.released);
        });
        var result = batch.run(render::add, driver);
        take();
        assertFalse(result.isDone());
        assertTrue(ready.isEmpty());
        assertEquals(1, driver.submitted);
        driver.complete = true;
        take();
        result.join();
        assertEquals(1, driver.closed);
        assertEquals(3, batch.jobs());
    }

    @Test void failedAndStaleLinksNeverPublishAndAlwaysRelease() throws Exception {
        for (boolean stale : List.of(false, true)) {
            var batch = batch(8);
            var driver = new Driver();
            batch.add(() -> assertTrue(batch.submit("a", PIPELINE, p -> fail("invalid link"))));
            batch.finishBaseLinks();
            var result = batch.run(render::add, driver);
            current.set(!stale);
            driver.fail = true;
            take();
            if (stale) assertThrows(CompletionException.class, result::join);
            else result.join();
            assertTrue(driver.released);
            assertEquals(1, driver.closed);
        }
    }

    @Test void emptyDoesNotScheduleOrAdvanceAnyClock() {
        var batch = batch(5);
        assertTrue(batch.run(task -> fail()).isDone());
        assertEquals(0, batch.slices());
        assertThrows(IllegalStateException.class, () -> batch.run(render::add));
    }

    @Test void renderThreadKeepsExactDispatchOrderingIncludingLateReceiverCandidates() throws Exception {
        var batch = batch(8);
        var order = new ArrayList<String>();
        batch.add(() -> {
            assertTrue(inPrewarm);
            order.add("hdr");
            clock.addAndGet(3);
        });
        batch.add(() -> {
            order.add("dbuffer");
            clock.addAndGet(5);
        });
        batch.add(() -> {
            order.add("gamma");
            clock.addAndGet(25);
        });
        batch.add(() -> {
            assertEquals(List.of("hdr", "dbuffer", "gamma"), order);
            batch.add(() -> order.add("decal"));
            batch.add(() -> order.add("receiver"));
        });
        var future = batch.run(render::add).thenRun(() -> order.add("done"));
        assertFalse(future.isDone());
        assertFalse(inPrewarm);
        assertEquals(List.of("hdr", "dbuffer"), order);
        clock.addAndGet(1_000_000); // An unrelated frame must not consume the active compile budget.
        take();
        assertEquals(List.of("hdr", "dbuffer", "gamma"), order);
        assertFalse(future.isDone());
        take();
        future.join();
        assertEquals(List.of("hdr", "dbuffer", "gamma", "decal", "receiver", "done"), order);
        assertEquals(3, batch.slices());
        assertEquals(6, batch.jobs());
        assertEquals(33, batch.activeNanos());
        assertEquals(25, batch.longestNanos());
    }

    @Test void staleReleaseEvenWithReusedDeviceDoesNotTouchAnOldJob() throws Exception {
        var previous = batch(1);
        var calls = new AtomicInteger();
        previous.add(() -> clock.incrementAndGet());
        previous.add(calls::incrementAndGet);
        var future = previous.run(render::add);
        current.set(false);
        take();
        assertInstanceOf(IllegalStateException.class,
                assertThrows(CompletionException.class, future::join).getCause());
        assertEquals(0, calls.get());
        current.set(true);
        var next = batch(1);
        next.add(calls::incrementAndGet);
        next.run(render::add).join();
        assertEquals(1, calls.get());
    }

    @Test void throwableRestoresScopeWithoutRunningSuccessCallback() throws Exception {
        var batch = batch(1);
        var expected = new AssertionError("driver");
        batch.add(() -> clock.incrementAndGet());
        batch.add(() -> { throw expected; });
        batch.add(() -> fail("later job"));
        var future = batch.run(render::add).thenRun(() -> fail("reload succeeded"));
        take();
        assertSame(expected, assertThrows(CompletionException.class, future::join).getCause());
        assertFalse(inPrewarm);
        assertTrue(render.isEmpty());
    }

    @Test void cancellationStopsAtTheNextRenderBoundary() throws Exception {
        var batch = batch(1);
        batch.add(() -> clock.incrementAndGet());
        batch.add(() -> fail("canceled"));
        var future = batch.run(render::add);
        assertTrue(future.cancel(false));
        take();
        assertTrue(future.isCancelled());
        assertEquals(1, batch.jobs());
    }

    @Test void executorShutdownDoesNotHangReloadOrRunGpuJobsOnScheduler() {
        var batch = batch(1);
        var rejected = new RejectedExecutionException();
        batch.add(() -> clock.incrementAndGet());
        batch.add(() -> fail("scheduler"));
        var future = batch.run(task -> { throw rejected; }).orTimeout(5, TimeUnit.SECONDS);
        assertSame(rejected, assertThrows(CompletionException.class, future::join).getCause());
        assertEquals(1, batch.jobs());
        assertFalse(inPrewarm);
    }
}
