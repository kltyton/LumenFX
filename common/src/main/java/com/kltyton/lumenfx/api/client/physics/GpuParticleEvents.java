package com.kltyton.lumenfx.api.client.physics;

import com.kltyton.lumenfx.effect.GpuPhysics.Trigger;
import java.util.concurrent.atomic.AtomicReferenceArray;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Optional, delayed visual notifications for JSON particle solvers. One render writer, one
 * consumer. Do not drive authoritative game state from these unordered, lossy events.
 * The caller owns the stream. Use a separate stream per logical effect if identity matters.
 */
public final class GpuParticleEvents implements AutoCloseable {
    public record Event(long frame, String emitter, Trigger trigger, int slot, Vec3 position,
                        Vec3 velocity, float speed) {}

    private final AtomicReferenceArray<Event> ring;
    private final int mask;
    private volatile long written, consumed, dropped, skipped;
    private volatile boolean closed;

    public GpuParticleEvents(int capacity, Trigger... triggers) {
        if (capacity < 1 || capacity > 65536) throw new IllegalArgumentException("Expected 1..65536 events");
        int bits = 0;
        for (Trigger trigger : triggers) bits |= 1 << trigger.ordinal();
        if (bits == 0) throw new IllegalArgumentException("Choose at least one event type");
        mask = bits;
        ring = new AtomicReferenceArray<>(capacity);
    }

    public @Nullable Event poll() {
        long head = consumed;
        if (head == written) return null;
        Event item = ring.getAndSet((int) (head % ring.length()), null);
        consumed = head + 1;
        return item;
    }

    public long droppedEvents() { return dropped; }
    public long skippedEmitterFrames() { return skipped; }
    public int triggerMask() { return closed ? 0 : mask; }

    /** Render-side producer interface. Never blocks a render submission on the consumer. */
    public void publish(Event item) {
        if (closed) return;
        long tail = written;
        if (tail - consumed >= ring.length()) { dropped++; return; }
        ring.set((int) (tail % ring.length()), item);
        written = tail + 1;
    }

    public void overflow(int count) { dropped += count; }
    public void skipEmitter() { skipped++; }
    /** Stop accepting events. Already queued events can still be drained. */
    @Override public void close() { closed = true; }
}
