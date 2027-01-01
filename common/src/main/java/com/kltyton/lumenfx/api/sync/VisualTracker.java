package com.kltyton.lumenfx.api.sync;

import com.kltyton.lumenfx.api.sync.VisualSync.Anchor;
import com.kltyton.lumenfx.api.sync.VisualSync.Start;
import com.kltyton.lumenfx.api.sync.VisualSync.Stop;
import com.kltyton.lumenfx.api.sync.VisualSync.Update;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiConsumer;

/** Server-thread tracker. P should be a session key, not a retained game object. */
public final class VisualTracker<P> implements AutoCloseable {
    private static final class View {
        String dimension;
        Anchor point;
        long tick = -1;
        int sent;
        // Latest full state for a new viewer, or the last replacement update for an existing one.
        final Map<Long, Boolean> pending = new LinkedHashMap<>();

        View(String dimension, Anchor point) {
            this.dimension = dimension;
            this.point = point;
        }
    }
    private final class Entry {
        Start state;
        final double radiusSquared;
        final Set<P> recipients = new HashSet<>();
        Entry(Start state, double radius) {
            this.state = state;
            radiusSquared = radius * radius;
        }
        void reconcile(P player, View view, boolean initial) {
            Anchor a = state.anchor(), b = view.point;
            double x = a.x() - b.x(), y = a.y() - b.y(), z = a.z() - b.z();
            boolean inside = state.dimension().equals(view.dimension) && x * x + y * y + z * z <= radiusSquared;
            if (inside && (initial || state.persistent()) && !recipients.contains(player)) {
                schedule(player, view, state, true);
                recipients.add(player);
            } else if (!inside && recipients.contains(player)) {
                stopFor(player, state.id());
                recipients.remove(player);
            }
        }
    }

    private final BiConsumer<P, byte[]> transport;
    private final int eventsPerTick;
    private final Map<P, View> viewers = new HashMap<>();
    private final Map<Long, Entry> active = new HashMap<>();
    private long now;
    private boolean closed;

    public VisualTracker(BiConsumer<P, byte[]> transport) {
        this(transport, 64);
    }

    /** Per-viewer pacing. Stops bypass the cap, just as they do in the receiver. */
    public VisualTracker(BiConsumer<P, byte[]> transport, int eventsPerTick) {
        this.transport = Objects.requireNonNull(transport);
        if (eventsPerTick < 1 || eventsPerTick > 64) throw new IllegalArgumentException("Expected 1..64 events per tick");
        this.eventsPerTick = eventsPerTick;
    }

    private void schedule(P player, View view, Start state, boolean start) {
        if (view.tick != now) { view.tick = now; view.sent = 0; }
        if (view.sent < eventsPerTick && view.pending.isEmpty()) {
            send(player, state, start);
            view.sent++;
        } else {
            view.pending.merge(state.id(), start, Boolean::logicalOr);
        }
    }

    private void send(P player, Start state, boolean start) {
        transport.accept(player, VisualSync.encode(start ? state : new Update(state.id(), state.parameters())));
    }

    private void flush(P player, View view) {
        if (view.tick != now) { view.tick = now; view.sent = 0; }
        var iterator = view.pending.entrySet().iterator();
        while (view.sent < eventsPerTick && iterator.hasNext()) {
            var entry = iterator.next();
            var instance = active.get(entry.getKey());
            if (instance != null && instance.recipients.contains(player)) {
                send(player, instance.state, entry.getValue());
                view.sent++;
            }
            iterator.remove();
        }
    }

    private void stopFor(P player, long id) {
        var view = viewers.get(player);
        // A still-queued Start was never visible. An Update may be discarded before Stop.
        if (view != null && !Boolean.TRUE.equals(view.pending.remove(id)))
            transport.accept(player, VisualSync.encode(new Stop(id)));
    }

    public int size() { return active.size(); }

    public void tick(long serverTick) {
        open();
        if (serverTick < now) throw new IllegalArgumentException("Server clock moved backwards");
        now = serverTick;
        active.values().removeIf(e -> {
            if (now < e.state.endTick()) return false;
            for (P player : e.recipients) viewers.get(player).pending.remove(e.state.id());
            return true;
        });
        viewers.forEach(this::flush);
    }

    public void track(P player, String dimension, double x, double y, double z) {
        open();
        Objects.requireNonNull(player);
        if (!viewers.containsKey(player) && viewers.size() >= 1024) throw new IllegalStateException("Viewer budget");
        Objects.requireNonNull(dimension);
        Anchor point = Anchor.at(x, y, z);
        var view = viewers.computeIfAbsent(player, key -> new View(dimension, point));
        view.dimension = dimension;
        view.point = point;
        for (Entry entry : active.values()) entry.reconcile(player, view, false);
    }

    /** After the client replaced its level/receiver, replay only in-range persistent instances. */
    public void rejoin(P player, String dimension, double x, double y, double z) {
        open();
        Objects.requireNonNull(dimension);
        Anchor.at(x, y, z);
        disconnect(player);
        track(player, dimension, x, y, z);
    }

    /** Forget a disconnected session. No network writes on a closed connection. */
    public void disconnect(P player) {
        viewers.remove(player);
        for (Entry entry : active.values()) entry.recipients.remove(player);
    }

    public void play(Start start, double radius) {
        open();
        if (!(radius > 0 && radius <= 512) || now < start.startTick() || now >= start.endTick())
            throw new IllegalArgumentException("Invalid radius or inactive visual event");
        if (active.size() >= 1024 || active.containsKey(start.id())) throw new IllegalStateException("Instance budget or ID");
        Entry entry = new Entry(start, radius);
        active.put(start.id(), entry);
        viewers.forEach((player, view) -> entry.reconcile(player, view, true));
    }

    /** Update tracking position only, without sending transforms to existing recipients. */
    public void move(long id, double x, double y, double z) {
        Entry entry = require(id);
        Start s = entry.state;
        if (s.anchor().entity() < 0) throw new IllegalArgumentException("World anchors are fixed");
        Anchor anchor = new Anchor(x, y, z, s.anchor().entity(), s.anchor().bone());
        entry.state = new Start(id, s.effect(), s.dimension(), anchor, s.startTick(), s.duration(), s.seed(),
                s.persistent(), s.parameters());
        viewers.forEach((player, view) -> entry.reconcile(player, view, false));
    }

    public void update(Update update) {
        Entry entry = require(update.id());
        Start s = entry.state;
        entry.state = new Start(s.id(), s.effect(), s.dimension(), s.anchor(), s.startTick(), s.duration(),
                s.seed(), s.persistent(), update.parameters());
        for (P player : entry.recipients) schedule(player, viewers.get(player), entry.state, false);
    }

    public void unload(String dimension, int entity) {
        if (entity < 0) throw new IllegalArgumentException("Expected entity ID");
        active.values().stream().map(e -> e.state)
                .filter(s -> s.dimension().equals(dimension) && s.anchor().entity() == entity)
                .map(Start::id).toList().forEach(this::stop);
    }

    public void stop(long id) {
        Entry entry = active.remove(id);
        if (entry != null) for (P player : entry.recipients) stopFor(player, id);
    }

    private Entry require(long id) {
        open();
        Entry entry = active.get(id);
        if (entry == null) throw new IllegalArgumentException("Unknown visual instance");
        return entry;
    }

    private void open() {
        if (closed) throw new IllegalStateException("Tracker closed");
    }

    @Override public void close() {
        closed = true;
        try {
            for (long id : Set.copyOf(active.keySet())) stop(id);
        } finally {
            active.clear();
            viewers.clear();
        }
    }
}
