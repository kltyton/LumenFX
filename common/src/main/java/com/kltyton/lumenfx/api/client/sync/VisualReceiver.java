package com.kltyton.lumenfx.api.client.sync;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.api.client.NiagaraAgeUpdate;
import com.kltyton.lumenfx.api.client.VfxEffects;
import com.kltyton.lumenfx.api.sync.VisualSync;
import com.kltyton.lumenfx.api.sync.VisualSync.Start;
import com.kltyton.lumenfx.api.sync.VisualSync.Stop;
import com.kltyton.lumenfx.api.sync.VisualSync.Update;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** Client-thread receiver, one per connection and level. Only local code chooses resource costs. */
public final class VisualReceiver implements AutoCloseable {
    public record Range(float min, float max) {
        public Range {
            if (!(min >= -1_000_000 && max <= 1_000_000 && min <= max))
                throw new IllegalArgumentException("Invalid visual parameter range");
        }
    }

    /** niagaraClock is opt-in for compatible solo systems or simulation cache playback. */
    public record Rule(int cost, int maxTicks, Map<String, Range> parameters, Set<String> bones, boolean niagaraClock) {
        public Rule {
            if (cost < 1 || cost > 65_536 || maxTicks < 1 || maxTicks > VisualSync.MAX_TICKS)
                throw new IllegalArgumentException("Invalid local visual rule");
            parameters = Map.copyOf(parameters);
            bones = Set.copyOf(bones);
        }
        boolean allows(Map<String, Float> values) {
            for (var pair : values.entrySet()) {
                Range range = parameters.get(pair.getKey());
                if (range == null || pair.getValue() < range.min || pair.getValue() > range.max) return false;
            }
            return true;
        }
    }

    @FunctionalInterface public interface Spawner {
        EffectHandle spawn(Start event, Pose pose, int elapsedTicks);
    }

    @FunctionalInterface public interface Attachment {
        /** Resolve a current world pose or return null when the owner or bone is absent. */
        @Nullable Pose resolve(int entity, String bone);
    }

    private static final class Live {
        final Start event;
        final EffectHandle handle;
        final Rule rule;
        final long clockOrigin;
        Map<String, Float> values = Map.of();

        Live(Start event, EffectHandle handle, Rule rule, long now) {
            this.event = event;
            this.handle = handle;
            this.rule = rule;
            // Seek at most one second on admission. Never simulate an entire remote history.
            clockOrigin = Math.max(event.startTick(), now - 20);
        }

        void replace(Map<String, Float> next) {
            for (String key : values.keySet()) if (!next.containsKey(key)) handle.removeParameter(key);
            next.forEach(handle::setParameter);
            values = next;
        }

        void time(long tick) {
            if (rule.niagaraClock) {
                handle.setNiagaraAgeUpdate(new NiagaraAgeUpdate(NiagaraAgeUpdate.Mode.DESIRED_AGE,
                        (tick - clockOrigin) * .05f, .05f, true, .001f, true));
            }
        }
    }

    private record Pending(Start event, Rule rule, long until) {}
    private final Map<Long, Pending> pending = new HashMap<>();
    private int graceTicks;
    private final Map<Long, Live> live = new HashMap<>();
    private final List<Live> draining = new ArrayList<>();
    private final String dimension;
    private final Map<String, Rule> rules;
    private final int budget;
    private final Spawner spawner;
    private final Attachment attachments;
    private int used, events;
    private long now;
    private boolean closed;

    public VisualReceiver(String dimension, long now, Map<String, Rule> rules, int budget,
                          Spawner spawner, Attachment attachments) {
        if (now < 0 || budget < 1 || budget > 65_536) throw new IllegalArgumentException("Invalid visual receiver");
        this.dimension = Objects.requireNonNull(dimension);
        this.now = now;
        this.rules = Map.copyOf(rules);
        this.budget = budget;
        this.spawner = Objects.requireNonNull(spawner);
        this.attachments = Objects.requireNonNull(attachments);
    }

    public static VisualReceiver forLevel(ClientLevel level, String dimension, Map<String, Rule> rules,
                                          int budget, Attachment bones) {
        return new VisualReceiver(dimension, level.getGameTime(), rules, budget,
                (s, pose, age) -> VfxEffects.spawn(level, Identifier.parse(s.effect()), pose.position(), s.seed()),
                (id, bone) -> {
                    var entity = level.getEntity(id);
                    if (entity == null || entity.isRemoved()) return null;
                    return bone.isEmpty() ? Pose.at(entity.position()) : bones.resolve(id, bone);
                });
    }

    /**
     * Reserve the normal local cost while a Start waits for entity tracking, a bone or clock sync.
     * A zero window retains immediate rejection. Never rebind a live instance after an unload.
     */
    public VisualReceiver admissionGrace(int ticks) {
        if (ticks < 0 || ticks > 100) throw new IllegalArgumentException("Expected 0..100 ticks");
        graceTicks = ticks;
        return this;
    }

    public int pendingCount() { return pending.size(); }
    public int size() { return live.size(); }
    public int usedCost() { return used; }

    /** Returns false on policy rejection. Malformed bytes throw IllegalArgumentException before spawning. */
    public boolean accept(byte[] bytes) {
        if (closed) return false;
        // Stops are always exactly ten bytes and may still retire resources under load.
        if (bytes.length != 10 || bytes[1] != 3) {
            if (events >= 64) return false;
            events++;
        }
        var message = VisualSync.decode(bytes);
        if (message instanceof Stop stop) {
            var waiting = pending.remove(stop.id());
            if (waiting != null) {
                used -= waiting.rule.cost;
                return true;
            }
            Live item = live.remove(stop.id());
            if (item == null) return false;
            retire(item);
            return true;
        }
        if (message instanceof Update update) {
            var waiting = pending.get(update.id());
            if (waiting != null) {
                if (!waiting.rule.allows(update.parameters())) return false;
                var s = waiting.event;
                var next = new Start(s.id(), s.effect(), s.dimension(), s.anchor(), s.startTick(), s.duration(),
                        s.seed(), s.persistent(), update.parameters());
                pending.put(s.id(), new Pending(next, waiting.rule, waiting.until));
                return true;
            }
            Live item = live.get(update.id());
            if (item == null || !item.rule.allows(update.parameters())) return false;
            item.replace(update.parameters());
            return true;
        }
        Start s = (Start) message;
        Rule rule = rules.get(s.effect());
        if (rule == null || !s.dimension().equals(dimension) || live.containsKey(s.id())
                || pending.containsKey(s.id()) || s.startTick() - now > graceTicks
                || s.endTick() <= now || s.duration() > rule.maxTicks()
                || used + rule.cost > budget || live.size() + draining.size() + pending.size() >= 256
                || !rule.allows(s.parameters())
                || !s.anchor().bone().isEmpty() && !rule.bones().contains(s.anchor().bone())) return false;
        Pose pose = s.startTick() > now ? null : resolve(s);
        if (pose != null) return admit(s, pose, rule);
        if (graceTicks == 0) return false;
        used += rule.cost;
        long deadline = now + Math.min(graceTicks, s.endTick() - now);
        pending.put(s.id(), new Pending(s, rule, deadline));
        return true;
    }

    private boolean admit(Start s, Pose pose, Rule rule) {
        EffectHandle handle = Objects.requireNonNull(spawner.spawn(s, pose, (int) (now - s.startTick())));
        if (!handle.isAlive()) return false;
        Live item = new Live(s, handle, rule, now);
        used += rule.cost;
        try {
            handle.setPose(pose);
            item.replace(s.parameters());
            item.time(now);
            live.put(s.id(), item);
            return true;
        } catch (RuntimeException failure) {
            retire(item);
            throw failure;
        }
    }

    private @Nullable Pose resolve(Start event) {
        var anchor = event.anchor();
        return anchor.entity() < 0 ? Pose.at(new Vec3(anchor.x(), anchor.y(), anchor.z()))
                : attachments.resolve(anchor.entity(), anchor.bone());
    }

    /** Use the synchronized game clock, not wall time. Recreate on level or connection change. */
    public void tick(long tick) {
        if (closed || tick < now) throw new IllegalStateException("Stale visual receiver or clock");
        if (tick != now) events = 0;
        now = tick;
        draining.removeIf(item -> {
            if (item.handle.isAlive()) return false;
            used -= item.rule.cost;
            return true;
        });
        live.values().removeIf(item -> {
            if (item.handle.isAlive() && !item.handle.stopping() && now < item.event.endTick()) {
                Pose pose = resolve(item.event);
                if (pose != null) {
                    if (item.event.anchor().entity() >= 0) item.handle.setPose(pose);
                    item.time(now);
                    return false;
                }
            }
            retire(item);
            return true;
        });
        var iterator = pending.values().iterator();
        while (iterator.hasNext()) {
            var item = iterator.next();
            var event = item.event;
            boolean expired = now >= event.endTick() || now > item.until;
            Pose pose = expired || now < event.startTick() ? null : resolve(event);
            if (pose == null && !expired && now < item.until) continue;
            iterator.remove();
            used -= item.rule.cost;
            if (pose != null) admit(event, pose, item.rule);
        }
    }

    private void retire(Live item) {
        item.handle.close();
        // close stops emission; particles can still be alive. Charge the tail until invalidation.
        if (item.handle.isAlive()) draining.add(item);
        else used -= item.rule.cost;
    }

    @Override public void close() {
        closed = true;
        for (Live item : live.values()) item.handle.close();
        live.clear();
        pending.clear();
        draining.clear();
        used = 0;
    }
}
