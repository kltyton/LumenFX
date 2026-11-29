package com.kltyton.lumenfx.api.client.attachment;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.function.Predicate;
import javax.annotation.Nullable;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;

/**
 * Reusable client attachment host that binds fixed per-entity locator slots to a {@link VfxEffects} asset,
 * tracks per-frame deduplication, and releases handles automatically when entities are removed or switch dimensions.
 */
public final class EntityLocatorAttachments {
    private static final long SEED_MIX = 0x9E3779B97F4A7C15L;
    private static final Set<EntityLocatorAttachments> REGISTRY = Collections.newSetFromMap(new WeakHashMap<>());

    private final ResourceLocation effect;
    private final int slotCount;
    private final Map<Entity, HostSlots> active = new IdentityHashMap<>();

    public EntityLocatorAttachments(ResourceLocation effect, int slotCount) {
        if (slotCount <= 0) {
            throw new IllegalArgumentException("slotCount must be positive: " + slotCount);
        }
        this.effect = Objects.requireNonNull(effect, "effect");
        this.slotCount = slotCount;
        synchronized (REGISTRY) {
            REGISTRY.add(this);
        }
    }

    public Session beginFrame(Entity host, Vec3 actorPosition, float uniformScale, long frameKey) {
        Objects.requireNonNull(host, "host");
        Objects.requireNonNull(actorPosition, "actorPosition");
        if (host.isRemoved()) {
            deactivate(host);
            return Session.INACTIVE;
        }
        HostSlots slots = active.get(host);
        if (slots == null) {
            slots = new HostSlots(this, host, slotCount);
            active.put(host, slots);
        }
        slots.session.update(actorPosition, uniformScale, frameKey);
        return slots.session;
    }

    public void deactivate(Entity host) {
        HostSlots removed = active.remove(host);
        if (removed != null) {
            removed.close();
        }
    }

    public void tick(@Nullable ClientLevel activeLevel) {
        deactivateWhere(activeLevel, null);
    }

    public void deactivateWhere(@Nullable ClientLevel activeLevel, @Nullable Predicate<Entity> shouldDeactivate) {
        var iterator = active.entrySet().iterator();
        while (iterator.hasNext()) {
            var entry = iterator.next();
            Entity host = entry.getKey();
            if (host.isRemoved() || activeLevel == null || host.level() != activeLevel
                    || (shouldDeactivate != null && shouldDeactivate.test(host))) {
                entry.getValue().close();
                iterator.remove();
            }
        }
    }

    public static void tickAll(@Nullable ClientLevel activeLevel) {
        EntityLocatorAttachments[] snapshot;
        synchronized (REGISTRY) {
            snapshot = REGISTRY.toArray(EntityLocatorAttachments[]::new);
        }
        for (EntityLocatorAttachments host : snapshot) {
            if (host != null) {
                host.tick(activeLevel);
            }
        }
    }

    private void sampleSlot(HostSlots slots, int slot, long frameKey, Entity host,
                            Vec3 worldPosition, float uniformScale) {
        if (slot < 0 || slot >= slotCount) {
            throw new IndexOutOfBoundsException("slot " + slot + " out of bounds [0, " + slotCount + ")");
        }
        if (active.get(host) != slots) {
            return;
        }
        if (!(host.level() instanceof ClientLevel level)) {
            throw new IllegalStateException("Locator attachments require a client level");
        }
        EffectHandle handle = slots.effects[slot];
        if (handle != null && handle.isAlive() && slots.sampledFrames[slot] == frameKey) {
            return;
        }
        if (handle == null || !handle.isAlive()) {
            if (!VfxEffects.hasEffect(effect)) {
                slots.effects[slot] = null;
                return;
            }
            long seed = host.getUUID().getLeastSignificantBits() ^ (slot + 1L) * SEED_MIX;
            handle = VfxEffects.spawn(level, effect, worldPosition, seed);
            if (!handle.isAlive()) {
                slots.effects[slot] = null;
                return;
            }
            slots.effects[slot] = handle;
        }
        handle.setPose(new EffectHandle.Pose(worldPosition, 0.0F, 0.0F, 0.0F, 1.0F, uniformScale));
        slots.sampledFrames[slot] = frameKey;
    }

    public static final class Session {
        private static final Session INACTIVE = new Session(null, null, null, Vec3.ZERO, 1.0F, 0L);

        private final @Nullable EntityLocatorAttachments owner;
        private final @Nullable HostSlots slots;
        private final @Nullable Entity host;
        private Vec3 actorPosition;
        private float uniformScale;
        private long frameKey;

        private Session(@Nullable EntityLocatorAttachments owner, @Nullable HostSlots slots, @Nullable Entity host,
                        Vec3 actorPosition, float uniformScale, long frameKey) {
            this.owner = owner;
            this.slots = slots;
            this.host = host;
            this.actorPosition = actorPosition;
            this.uniformScale = uniformScale;
            this.frameKey = frameKey;
        }

        public boolean isActive() {
            return owner != null && slots != null && host != null;
        }

        public long frameKey() {
            return frameKey;
        }

        private void update(Vec3 actorPosition, float uniformScale, long frameKey) {
            this.actorPosition = actorPosition;
            this.uniformScale = uniformScale;
            this.frameKey = frameKey;
        }

        public void sampleLocalIfFrame(int slot, Vec3 localOffset, long expectedFrame) {
            if (frameKey == expectedFrame) {
                sampleLocal(slot, localOffset);
            }
        }

        public void sampleLocal(int slot, Vec3 localOffset) {
            if (!isActive()) return;
            sampleWorld(slot, actorPosition.add(localOffset));
        }

        public void sampleWorld(int slot, Vec3 worldPosition) {
            if (!isActive()) return;
            owner.sampleSlot(slots, slot, frameKey, host, worldPosition, uniformScale);
        }
    }

    private static final class HostSlots {
        private final @Nullable EffectHandle[] effects;
        private final long[] sampledFrames;
        private final Session session;

        private HostSlots(EntityLocatorAttachments owner, Entity host, int count) {
            this.effects = new EffectHandle[count];
            this.sampledFrames = new long[count];
            this.session = new Session(owner, this, host, Vec3.ZERO, 1.0F, 0L);
        }

        private void close() {
            for (int i = 0; i < effects.length; i++) {
                if (effects[i] != null) {
                    effects[i].close();
                    effects[i] = null;
                }
            }
        }
    }
}
