package com.kltyton.lumenfx.client.resource.texture;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.client.render.compute.RenderUploadBatch;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class TextureDecodeYieldTest {
    private final LinkedBlockingQueue<Runnable> render = new LinkedBlockingQueue<>();
    private final class Batch extends RenderUploadBatch<String> {
        int attempts, flushes, release, closed, published;
        boolean ready, cancel;
        Batch(boolean sliced) { super(sliced, () -> 10L); }
        CompletableFuture<Void> start() {
            return run(render::add, attach -> {
                attach.accept(() -> "candidate");
                return CompletableFuture.completedFuture(null);
            });
        }
        @Override protected void checkCurrent() { if (cancel) throw new CancellationException(); }
        @Override protected void begin() {}
        @Override protected boolean next() {
            attempts++;
            if (attempts > 10) throw new AssertionError("spinning");
            return ready || deferCpuStep();
        }
        @Override protected void flush() { flushes++; }
        @Override protected void publish(String candidate) { assertEquals("candidate",candidate); published++; }
        @Override protected void release() { release++; }
        @Override protected void closeCandidate(String candidate) { closed++; }
    }

    private void turn() throws Exception {
        var r = render.poll(5,TimeUnit.SECONDS);assertNotNull(r);r.run();
    }
    @AfterEach void clear() { RenderUploadBatch.cancelPending(); }

    @Test void workerWaitYieldsOnceAndNeverPublishesBeforeCompletion() throws Exception {
        var batch = new Batch(true);
        var done = batch.start();
        assertEquals(1,batch.attempts);
        turn();
        assertEquals(2,batch.attempts);
        assertFalse(done.isDone());assertEquals(0,batch.flushes);assertEquals(0,batch.published);
        batch.ready = true;
        turn();
        assertTrue(done.isDone()); assertFalse(done.isCompletedExceptionally());
        assertEquals(3,batch.attempts);assertEquals(1,batch.release);assertEquals(1,batch.published);
    }

    @Test void queuedCancellationAndSupersessionReleaseBothSides() throws Exception {
        var first = new Batch(true);var old = first.start();
        var second = new Batch(true);var newer = second.start();
        second.cancel = true;
        for (int i=0; i<2; i++) turn();
        assertTrue(old.isCompletedExceptionally());assertTrue(newer.isCompletedExceptionally());
        for (var b : new Batch[]{first,second}) {
            assertEquals(1,b.release);assertEquals(1,b.closed);assertEquals(0,b.published);
        }
    }

    @Test void synchronousHostNeverWaitsForItself() {
        var batch = new Batch(false);batch.ready = true;
        assertFalse(batch.start().isCompletedExceptionally());
        assertEquals(1,batch.attempts);assertEquals(1,batch.published);
        assertTrue(new Batch(false).start().isCompletedExceptionally());
    }
}
