package com.kltyton.lumenfx.client.render.compute;

import com.kltyton.lumenfx.client.playback.EffectTeardown;
import com.mojang.logging.LogUtils;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;

/** One render-owned staging area. Only the complete transaction can replace live resources. */
public abstract class RenderUploadBatch<C> {
    private static final long BUDGET = TimeUnit.MILLISECONDS.toNanos(5);
    // Some host reloads pump queued render tasks without producing new display frames.
    private static final long NO_FRAME = TimeUnit.MILLISECONDS.toNanos(20);
    private static @Nullable RenderUploadBatch<?> active;

    private final Thread owner = Thread.currentThread();
    private final LongSupplier frame;
    private final LongSupplier clock;
    private final long budget;
    private final boolean sliced;
    private @Nullable C candidate;
    private @Nullable Runnable releasePreparation;
    private long previousFrame;
    private long stoppedAt;
    private boolean yielded;
    private boolean closed;
    private boolean started;
    private boolean busy;
    private boolean waiting;
    private int work;
    private int slices;
    private int noFrameResumes;
    private long began;
    private long longest;
    private long activeNanos;
    private volatile boolean abandoned;

    protected RenderUploadBatch(boolean sliced, LongSupplier frame) {
        this(sliced, frame, System::nanoTime, BUDGET);
    }

    RenderUploadBatch(boolean sliced, LongSupplier frame, LongSupplier clock, long budget) {
        this.sliced = sliced;
        this.frame = frame;
        this.clock = clock;
        this.budget = budget;
    }

    protected final boolean canDefer() { return sliced; }

    /** Yield an unfinished CPU step without charging a GPU submission or spinning until the frame budget. */
    protected final boolean deferCpuStep() {
        if (!sliced || !busy) throw new IllegalStateException("Only a sliced render step may defer");
        waiting = true;
        return false;
    }

    protected abstract void checkCurrent();
    protected abstract void begin();
    protected abstract boolean next();
    protected abstract void flush();
    protected abstract void publish(C candidate);
    protected abstract void release();
    protected abstract void closeCandidate(C candidate);

    public final CompletableFuture<Void> run(Executor render,
            Function<Consumer<Supplier<C>>, CompletableFuture<Void>> prepare) {
        assertRender();
        if (started) throw new IllegalStateException("Texture transaction already started");
        started = true;
        try {
            if (sliced) {
                cancelPending();
                active = this;
            }
            checkCurrent();
            return prepare.apply(this::attach).thenCompose(ignored -> {
                assertRender();
                requireActive();
                if (candidate == null) throw new IllegalStateException("Missing prepared render resources");
                busy = true;
                try { begin(); }
                finally { busy = false; }
                return RenderLoadSlices.run(render, this::advance, this::commit, this::close);
            }).whenComplete((ignored, failure) -> {
                if (failure == null) return;
                // Scheduler rejection can happen after shutdown. Never call GPU destructors on its thread.
                if (Thread.currentThread() != owner) abandoned = true;
                else close();
            });
        } catch (RuntimeException | Error failure) {
            try { close(); }
            catch (RuntimeException | Error other) { if (failure != other) failure.addSuppressed(other); }
            throw failure;
        }
    }

    /** The driver links remain render-owned until installed, cancelled or superseded. */
    final CompletableFuture<Void> prepareSlices(Executor render, BooleanSupplier advance, Runnable ready,
                                                 Runnable release) {
        assertRender();
        if (releasePreparation != null) throw new IllegalStateException("Prewarm already active");
        releasePreparation = release;
        return RenderLoadSlices.run(render, () -> {
            assertRender();
            requireActive();
            busy = true;
            try { return advance.getAsBoolean(); }
            finally { busy = false; }
        }, () -> {
            requireActive();
            ready.run();
        }, this::closePreparation);
    }

    private void closePreparation() {
        assertRender();
        Runnable release = releasePreparation;
        releasePreparation = null;
        if (release != null) release.run();
    }

    private void attach(Supplier<C> create) {
        assertRender();
        requireActive();
        if (candidate != null) throw new IllegalStateException("Render resources already prepared");
        // Shutdown or another reload may re-enter while a native resource constructor runs.
        busy = true;
        try { candidate = Objects.requireNonNull(create.get()); }
        finally { busy = false; }
        requireActive();
    }

    private void assertRender() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Texture work left the render thread");
    }

    private void requireActive() {
        if (closed || abandoned || (sliced && active != this)) throw new CancellationException("Superseded effect resources");
        checkCurrent();
    }

    private boolean advance() {
        assertRender();
        requireActive();
        if (!sliced) {
            while (!next()) { /* Synchronous host. */ }
            return true;
        }
        long start = clock.getAsLong();
        long current = frame.getAsLong();
        if (yielded && current == previousFrame) {
            if (start - stoppedAt < NO_FRAME) return false;
            noFrameResumes++;
        }
        yielded = false;
        if (slices == 0) began = start;
        boolean progressed = false;
        busy = true;
        try {
            do {
                waiting = false;
                boolean done = next();
                requireActive();
                if (waiting) {
                    if (!progressed) return false;
                    break;
                }
                if (!progressed) slices++;
                progressed = true;
                work++;
                if (done) return true;
            } while (clock.getAsLong() - start < budget);
            flush();
            requireActive();
            previousFrame = current;
            stoppedAt = clock.getAsLong();
            yielded = true;
            return false;
        } finally {
            busy = false;
            long elapsed = clock.getAsLong() - start;
            activeNanos += elapsed;
            longest = Math.max(longest, elapsed);
        }
    }

    private void commit() {
        assertRender();
        requireActive();
        // commitReload retires the old renderer. Its teardown must not abort its own successor.
        if (active == this) active = null;
        publish(Objects.requireNonNull(candidate));
        if (slices > 1) {
            LogUtils.getLogger().info("LumenFX texture install steps={}, slices={}, resumed without frame={}, "
                            + "active={} ms, longest={} ms, elapsed={} ms",
                    work, slices, noFrameResumes, activeNanos / 1_000_000, longest / 1_000_000,
                    (clock.getAsLong() - began) / 1_000_000);
        }
    }

    private void close() {
        assertRender();
        if (closed) return;
        closed = true;
        if (active == this) active = null;
        C held = candidate;
        candidate = null;
        try (var cleanup = new EffectTeardown()) {
            cleanup.run(this::closePreparation);
            cleanup.run(this::release);
            if (held != null) cleanup.run(() -> closeCandidate(held));
        }
    }

    /** Recovery for a render-executor rejection while the process is still drawing. */
    public static void onFrame() {
        if (active != null && active.abandoned) cancelPending();
    }

    /** Render thread shutdown, or a new validated reload superseding unfinished work. */
    public static void cancelPending() {
        RenderUploadBatch<?> pending = active;
        if (pending == null) return;
        pending.assertRender();
        active = null;
        pending.abandoned = true;
        if (!pending.busy) pending.close();
    }
}
