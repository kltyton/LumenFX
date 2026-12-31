package com.kltyton.lumenfx.client.resource.texture;

import static org.junit.jupiter.api.Assertions.*;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletionException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

final class TextureDecodeWindowTest {
    private static final long MB = 1024L * 1024;
    private final ArrayDeque<Runnable> work = new ArrayDeque<>();
    private final List<Integer> decoded = new ArrayList<>();
    private final List<Integer> closed = new ArrayList<>();

    private final class Img implements TextureDecodeWindow.Image {
        private final int value;
        Img(int value) { this.value = value; decoded.add(value); }
        @Override public long bytes() { return value * MB; }
        @Override public void close() { assertFalse(closed.contains(value), "double close"); closed.add(value); }
    }

    @Test void onlyOneCpuTaskAndNoSynchronousWait() {
        var q = new ArrayDeque<>(List.of(1,2,16,4,5));
        try (var b = new TextureDecodeWindow<Integer,Img>(work::addLast, x -> true, Img::new)) {
            for (int k=0; k<60; k++) assertFalse(b.ready(q));
            assertEquals(1, work.size());
            assertTrue(decoded.isEmpty());
            work.removeFirst().run();
            assertEquals(List.of(1,2,16), decoded);
            for (int n : List.of(1,2,16)) {
                assertTrue(b.ready(q));
                try (var image = b.take(q.removeFirst())) { assertEquals(n, image.value); }
            }
            assertFalse(b.ready(q));
            work.removeFirst().run();
            assertTrue(b.ready(q));
            assertEquals(List.of(1,2,16,4), decoded);
        }
        assertEquals(decoded, closed);
    }

    @Test void atMostFourMissesAndRegisteredEntriesStayOnHost() {
        var q = new ArrayDeque<>(List.of(9,1,2,3,4,5));
        try (var b = new TextureDecodeWindow<Integer,Img>(Runnable::run, x -> x!=9, x -> {
            decoded.add(x); return null;
        })) {
            assertTrue(b.ready(q)); assertNull(b.take(q.removeFirst())); assertTrue(decoded.isEmpty());
            assertTrue(b.ready(q)); assertEquals(List.of(1,2,3,4),decoded);
            assertNull(b.take(q.removeFirst()));
            assertThrows(IllegalStateException.class, () -> b.take(3));
        }
    }

    @Test void supersededPendingResultIsReleased() {
        var q = new ArrayDeque<>(List.of(1,2,3,8));
        var b = new TextureDecodeWindow<Integer,Img>(work::addLast, i -> true, Img::new);
        assertFalse(b.ready(q));
        work.removeFirst().run();
        b.close(); b.close();
        assertEquals(List.of(1,2,3),closed);
        assertEquals(decoded,closed);
        assertThrows(IllegalStateException.class, () -> b.ready(q));
    }

    @Test void cancelledBeforeWorkerDoesNotRead() {
        var q = new ArrayDeque<>(List.of(2,16));
        var b = new TextureDecodeWindow<Integer,Img>(work::addLast, i -> true, Img::new);
        assertFalse(b.ready(q));
        b.close(); work.removeFirst().run();
        assertTrue(decoded.isEmpty()); assertTrue(closed.isEmpty());
    }

    @Test void cancelledDuringDecodeReleasesLateResultsExactlyOnce() throws Exception {
        var begin = new CountDownLatch(1);
        var letGo = new CountDownLatch(1);
        var ended = new CountDownLatch(1);
        var q = new ArrayDeque<>(List.of(1,2,16));
        var b = new TextureDecodeWindow<Integer,Img>(task -> {
            var t = new Thread(() -> { try { task.run(); } finally { ended.countDown(); } });
            t.setDaemon(true); t.start();
        }, i -> true, i -> {
            begin.countDown();
            try { if (!letGo.await(5,TimeUnit.SECONDS)) throw new AssertionError("never released"); }
            catch (InterruptedException e) { throw new AssertionError(e); }
            return new Img(i);
        });
        try {
            assertFalse(b.ready(q)); assertTrue(begin.await(5,TimeUnit.SECONDS));
            b.close();
        } finally { letGo.countDown(); }
        assertTrue(ended.await(5,TimeUnit.SECONDS));
        assertEquals(List.of(1),decoded); assertEquals(decoded,closed);
    }

    @Test void failuresAreNotDowngradedAndCompletedImagesAreReleased() {
        var q = new ArrayDeque<>(List.of(1,2,16));
        var cause = new AssertionError("native decoder");
        try (var b = new TextureDecodeWindow<Integer,Img>(Runnable::run, i -> true, i -> {
            if (i == 2) throw cause;
            return new Img(i);
        })) {
            assertSame(cause,assertThrows(CompletionException.class, () -> b.ready(q)).getCause());
            assertEquals(List.of(1),closed);
        }
        try (var b = new TextureDecodeWindow<Integer,Img>(task -> { throw new RejectedExecutionException(); }, i -> true, Img::new)) {
            assertThrows(RejectedExecutionException.class, () -> b.ready(q));
        }
    }

    @Test void workerMayNotConsumeOrCloseRenderQueue() throws Exception {
        var q = new ArrayDeque<>(List.of(1,2));
        var failures = new AtomicInteger();
        try (var b = new TextureDecodeWindow<Integer,Img>(Runnable::run, i -> true, Img::new)) {
            var t = new Thread(() -> {
                try { b.ready(q); } catch (IllegalStateException expected) { failures.incrementAndGet(); }
                try { b.take(1); } catch (IllegalStateException expected) { failures.incrementAndGet(); }
                try { b.close(); } catch (IllegalStateException expected) { failures.incrementAndGet(); }
            });
            t.start(); t.join(5000);
            assertEquals(3, failures.get());assertTrue(decoded.isEmpty());
        }
    }
}
