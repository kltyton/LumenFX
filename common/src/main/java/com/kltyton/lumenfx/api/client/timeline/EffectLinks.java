package com.kltyton.lumenfx.api.client.timeline;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.UnityParticleCollisionEvent;
import com.kltyton.lumenfx.api.client.UnityParticleTriggerEvent;
import com.kltyton.lumenfx.api.client.VfxEffects;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.PriorityQueue;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * One bounded event scope per effect family. Construct, subscribe, drain and close on the client
 * thread. Producers may post immutable snapshots from any thread. Handlers run outside the queue
 * lock. Only children created through this scope belong to it. Close on level unload.
 */
public final class EffectLinks implements AutoCloseable {
    public enum Kind {
        SPAWN, DEATH, COLLISION, ENTER_VOLUME, EXIT_VOLUME, THRESHOLD, TIMER, DISTANCE,
        WATER_CONTACT, ENTITY_CONTACT, SURFACE_CONTACT, CONSTRAINT_BREAK, FRACTURE,
        TEMPERATURE, DENSITY, USER
    }

    public record Event(EffectHandle source, Kind kind, String key, Vec3 position, double value, long seed) {
        public Event {
            Objects.requireNonNull(source);
            Objects.requireNonNull(kind);
            if (key.isBlank() || key.length() > 256 || !Double.isFinite(value)
                    || !Double.isFinite(position.x) || !Double.isFinite(position.y) || !Double.isFinite(position.z))
                throw new IllegalArgumentException("Invalid effect event");
        }
    }

    public record Limits(int capacity, int perTick, int depth, int children) {
        public static final Limits DEFAULT = new Limits(256, 64, 8, 32);
        public Limits {
            if (capacity < 1 || capacity > 65536 || perTick < 1 || perTick > capacity
                    || depth < 1 || depth > 32 || children < 0 || children > 4096)
                throw new IllegalArgumentException("Invalid effect link limits");
        }
    }

    @FunctionalInterface
    public interface Subscription extends AutoCloseable {
        @Override void close();
    }

    @FunctionalInterface
    public interface Spawner {
        EffectHandle spawn(Identifier id, Vec3 position, long seed);
    }

    private record Pending(Event event, int priority, long order, int depth, @Nullable Pending parent) {}
    private record Rule(Kind kind, int priority, Predicate<Event> filter, Consumer<Event> action) {}

    private final Thread owner = Thread.currentThread();
    private final Limits limits;
    private final Spawner spawner;
    private final Map<EffectHandle, List<Identifier>> children = new IdentityHashMap<>();
    private final PriorityQueue<Pending> queue = new PriorityQueue<>(
            Comparator.comparingInt(Pending::priority).reversed().thenComparingLong(Pending::order));
    private volatile List<Rule> rules = List.of();
    private @Nullable Pending current;
    private long order, rejected;
    private int created;
    private boolean closed, draining, spawning;

    public EffectLinks(ClientLevel level, Limits limits) {
        this((id, position, seed) -> VfxEffects.spawn(level, id, position, seed), limits);
    }

    public EffectLinks(Spawner spawner, Limits limits) {
        this.spawner = Objects.requireNonNull(spawner);
        this.limits = Objects.requireNonNull(limits);
    }

    /** Higher priority first, insertion order for ties. Subscription changes take effect on the next event. */
    public Subscription on(Kind kind, int priority, Predicate<Event> filter, Consumer<Event> action) {
        owner();
        if (closed || rules.size() >= 128) throw new IllegalStateException("Closed or full effect scope");
        var rule = new Rule(Objects.requireNonNull(kind), priority, Objects.requireNonNull(filter), Objects.requireNonNull(action));
        var next = new ArrayList<>(rules);
        next.add(rule);
        next.sort(Comparator.comparingInt(Rule::priority).reversed());
        rules = List.copyOf(next);
        return () -> {
            owner();
            rules = rules.stream().filter(item -> item != rule).toList();
        };
    }

    /** Returns false on closed scope, overflow, repeated causal edge or exceeded depth. */
    public synchronized boolean post(Event event, int priority) {
        Objects.requireNonNull(event);
        Pending parent = Thread.currentThread() == owner ? current : null;
        int depth = parent == null ? 1 : parent.depth + 1;
        if (closed || queue.size() >= limits.capacity || depth > limits.depth) return reject();
        for (var p = parent; p != null; p = p.parent) {
            if (p.event.source == event.source && p.event.kind == event.kind && p.event.key.equals(event.key))
                return reject();
        }
        queue.add(new Pending(event, priority, order++, depth, parent));
        return true;
    }

    /** Call once per client tick. Exceptions propagate with the offending event removed. */
    public int drain() {
        owner();
        if (draining) throw new IllegalStateException("Recursive event drain");
        draining = true;
        int handled = 0;
        try {
            while (!closed && handled < limits.perTick) {
                synchronized (this) { current = queue.poll(); }
                if (current == null) break;
                handled++;
                Event event = current.event;
                if (event.kind != Kind.DEATH && !event.source.isAlive()) continue;
                for (Rule rule : rules) {
                    if (closed) break;
                    if (rule.kind == event.kind && rule.filter.test(event) && !closed) rule.action.accept(event);
                }
            }
            return handled;
        } finally {
            current = null;
            draining = false;
        }
    }

    /**
     * Call from a handler. The depth, repeated asset IDs and lifetime creation budget are checked
     * before entering the host. A successful request emits SPAWN for the new handle.
     */
    public @Nullable EffectHandle spawn(Identifier id) {
        owner();
        Objects.requireNonNull(id);
        if (current == null || spawning) throw new IllegalStateException("Spawn requires an active handler");
        Event event = current.event;
        var lineage = children.getOrDefault(event.source, List.of());
        if (closed || created >= limits.children || current.depth >= limits.depth
                || lineage.size() >= limits.depth || lineage.contains(id) || id.toString().length() > 256) {
            reject();
            return null;
        }
        created++;
        spawning = true;
        try {
            EffectHandle child = Objects.requireNonNull(spawner.spawn(id, event.position, event.seed));
            if (closed) { child.close(); return null; }
            var next = new ArrayList<>(lineage);
            next.add(id);
            children.put(child, List.copyOf(next));
            post(new Event(child, Kind.SPAWN, id.toString(), event.position, 0, event.seed), current.priority);
            return child;
        } finally { spawning = false; }
    }

    /** For use with an existing Unity collision listener. Stops expanding hits at queue capacity. */
    public int collisions(EffectHandle source, UnityParticleCollisionEvent contacts, long seed) {
        int count = 0;
        for (var hit : contacts.hits()) {
            if (!post(new Event(source, Kind.COLLISION, contacts.emitter(), hit.intersection(),
                    hit.incidentVelocity().length(), seed + count), 0)) break;
            count++;
        }
        return count;
    }

    public boolean transition(EffectHandle source, UnityParticleTriggerEvent trigger, long seed) {
        Kind kind = switch (trigger.type()) {
            case ENTER -> Kind.ENTER_VOLUME;
            case EXIT -> Kind.EXIT_VOLUME;
            default -> null;
        };
        return kind != null && post(new Event(source, kind, trigger.emitter(), trigger.position(), trigger.time(), seed), 0);
    }

    public synchronized long rejected() { return rejected; }
    public synchronized int pending() { return queue.size(); }
    private synchronized boolean reject() { rejected++; return false; }

    @Override public void close() {
        owner();
        synchronized (this) { closed = true; queue.clear(); }
        rules = List.of();
        children.keySet().forEach(EffectHandle::close);
        children.clear();
    }

    private void owner() {
        if (Thread.currentThread() != owner) throw new IllegalStateException("Use the owning client thread");
    }
}
