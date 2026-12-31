package com.kltyton.lumenfx.client.resource.texture;

import com.kltyton.lumenfx.client.playback.EffectTeardown;
import com.mojang.logging.LogUtils;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.function.Function;
import java.util.function.Predicate;
import org.jspecify.annotations.Nullable;

/** One CPU task per window. Staging is owned by the worker until handed to the render thread. */
final class TextureDecodeWindow<K, T extends TextureDecodeWindow.Image> implements AutoCloseable {
    static final int LIMIT = 4;
    static final long PRIOR_BYTES = 4L * 1024 * 1024;

    interface Image extends AutoCloseable {
        long bytes();
        @Override void close();
    }

    private record Entry<K,T>(K key, @Nullable T value) {}

    private final Executor worker;
    private final Predicate<K> eligible;
    private final Function<K, @Nullable T> decode;
    private final Thread owner = Thread.currentThread();
    private final ArrayDeque<Entry<K,T>> staged = new ArrayDeque<>();
    private @Nullable CompletableFuture<ArrayDeque<Entry<K,T>>> loading;
    private volatile boolean closed;

    TextureDecodeWindow(Executor worker, Predicate<K> eligible, Function<K, @Nullable T> decode) {
        this.worker = worker;
        this.eligible = eligible;
        this.decode = decode;
    }

    /** A false result means leave this entire step for a later render task. Never wait on the worker. */
    boolean ready(Deque<K> remaining) {
        requireOwner();
        if (closed) throw new IllegalStateException("Texture decode window closed");
        if (remaining.isEmpty()) throw new IllegalArgumentException("No fallback texture");
        if (loading == null && staged.isEmpty()) {
            var keys = new ArrayList<K>(LIMIT);
            for (K key : remaining) {
                if (keys.size() == LIMIT || !eligible.test(key)) break;
                keys.add(key);
            }
            if (keys.isEmpty()) return true;
            loading = CompletableFuture.supplyAsync(() -> {
                var result = new ArrayDeque<Entry<K,T>>();
                try {
                    long bytes = 0;
                    for (K key : keys) {
                        if (closed || bytes >= PRIOR_BYTES) break;
                        T value = decode.apply(key);
                        result.addLast(new Entry<>(key, value));
                        if (value != null) bytes += value.bytes();
                    }
                    return result;
                } catch (RuntimeException | Error failure) {
                    try { release(result); }
                    catch (RuntimeException | Error cleanup) { if (cleanup != failure) failure.addSuppressed(cleanup); }
                    throw failure;
                }
            }, worker);
        }
        if (loading != null) {
            if (!loading.isDone()) return false;
            var complete = loading;
            loading = null;
            staged.addAll(complete.join());
        }
        if (staged.isEmpty() || !Objects.equals(staged.getFirst().key(), remaining.getFirst()))
            throw new IllegalStateException("Fallback texture order changed");
        return true;
    }

    /** Ownership transfers to the caller, including when the texture became registered in the interim. */
    @Nullable T take(K key) {
        requireOwner();
        if (closed || loading != null) throw new IllegalStateException("Texture not ready");
        if (staged.isEmpty()) return null;
        if (!Objects.equals(staged.getFirst().key(), key)) throw new IllegalStateException("Unexpected fallback texture");
        return staged.removeFirst().value();
    }

    private void requireOwner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Texture staging left the render thread");
    }

    private static <K,T extends Image> void release(ArrayDeque<Entry<K,T>> entries) {
        try (var cleanup = new EffectTeardown()) {
            while (!entries.isEmpty()) {
                T value = entries.removeFirst().value();
                if (value != null) cleanup.run(value::close);
            }
        }
    }

    @Override public void close() {
        requireOwner();
        if (closed) return;
        closed = true;
        if (loading != null) {
            // Cancelling the future could strand a NativeImage that is still being decoded.
            var abandoned = loading;
            loading = null;
            abandoned.thenAccept(TextureDecodeWindow::release).whenComplete((unused, failure) -> {
                if (failure != null) LogUtils.getLogger().warn("Abandoned vanilla texture decode failed", failure);
            });
        }
        release(staged);
    }
}
