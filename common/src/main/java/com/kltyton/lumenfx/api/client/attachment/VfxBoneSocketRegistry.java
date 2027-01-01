package com.kltyton.lumenfx.api.client.attachment;

import com.kltyton.lumenfx.client.compat.interop.CreateStructures;
import com.kltyton.lumenfx.client.compat.interop.PlayerModelSockets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Unified zero-hard-dependency Bone Socket & Final Pose Query SPI (C11/C12/L48).
 *
 * <p>Allows optional sibling runtimes (such as KBR Lite, PALMore, AnimCue, or custom animation mods)
 * to register authoritative final-pose socket providers in Minecraft right-handed world meters
 * (Y-up, unit quaternion {@code (x, y, z, w)}). Provider updates are published atomically via
 * copy-on-write snapshot replacement so concurrent readers never observe partial state.</p>
 */
public final class VfxBoneSocketRegistry {
    private static final float MIN_QUAT_NORM_SQ = 1.0e-12f;

    /** Immutable world-space socket/bone transform snapshot (C03/C04/C11). */
    public record SocketTransform(
            Vec3 worldPosition,
            Quaternionf worldRotation,
            float scaleX,
            float scaleY,
            float scaleZ,
            @Nullable Vec3 actorPosition
    ) {
        public SocketTransform {
            Objects.requireNonNull(worldPosition, "worldPosition");
            Objects.requireNonNull(worldRotation, "worldRotation");
            if (!Double.isFinite(worldPosition.x) || !Double.isFinite(worldPosition.y) || !Double.isFinite(worldPosition.z)
                    || !Float.isFinite(scaleX) || !Float.isFinite(scaleY) || !Float.isFinite(scaleZ)) {
                throw new IllegalArgumentException("SocketTransform coordinates and scale must be finite");
            }
            if (actorPosition != null && (!Double.isFinite(actorPosition.x)
                    || !Double.isFinite(actorPosition.y) || !Double.isFinite(actorPosition.z))) {
                throw new IllegalArgumentException("SocketTransform actorPosition must be finite");
            }
            float qx = worldRotation.x, qy = worldRotation.y, qz = worldRotation.z, qw = worldRotation.w;
            if (!Float.isFinite(qx) || !Float.isFinite(qy) || !Float.isFinite(qz) || !Float.isFinite(qw)) {
                throw new IllegalArgumentException("SocketTransform rotation quaternion must be finite");
            }
            float normSq = qx * qx + qy * qy + qz * qz + qw * qw;
            if (!Float.isFinite(normSq) || normSq < MIN_QUAT_NORM_SQ) {
                throw new IllegalArgumentException("SocketTransform rotation quaternion must be non-zero");
            }
            worldRotation = new Quaternionf(qx, qy, qz, qw).normalize();
        }

        public SocketTransform(Vec3 worldPosition, Quaternionf worldRotation) {
            this(worldPosition, worldRotation, 1.0f, 1.0f, 1.0f, null);
        }

        /** Defensive copy so caller mutations never corrupt cached immutable transforms (C03). */
        @Override
        public Quaternionf worldRotation() {
            return new Quaternionf(worldRotation);
        }

        public Quaternionf rotationCopy() {
            return new Quaternionf(worldRotation);
        }

        /** Returns uniform effective scale (geometric/arithmetic mean of finite positive axes, fallback 1.0). */
        public float uniformScale() {
            float sx = Math.abs(scaleX);
            float sy = Math.abs(scaleY);
            float sz = Math.abs(scaleZ);
            float avg = (sx + sy + sz) / 3.0f;
            return (Float.isFinite(avg) && avg > 1.0e-4f) ? avg : 1.0f;
        }
    }

    /** Optional cross-library bone/socket pose provider (C11/C12). */
    @FunctionalInterface
    public interface BoneSocketProvider {
        @Nullable SocketTransform sampleSocket(Entity entity, String socketName, float partialTick);
    }

    private record Entry(String id, int priority, BoneSocketProvider provider) { }

    private static final Comparator<Entry> BY_PRIORITY_DESC =
            Comparator.comparingInt(Entry::priority).reversed().thenComparing(Entry::id);
    private static final Object PROVIDERS_LOCK = new Object();
    private static volatile List<Entry> PROVIDERS = List.of();

    /** Atomically registers or replaces a named socket provider; higher {@code priority} takes precedence. */
    public static void registerProvider(String id, int priority, BoneSocketProvider provider) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Provider id must not be blank");
        Objects.requireNonNull(provider, "provider");
        synchronized (PROVIDERS_LOCK) {
            List<Entry> next = new ArrayList<>(PROVIDERS.size() + 1);
            for (Entry existing : PROVIDERS) {
                if (!existing.id().equals(id)) {
                    next.add(existing);
                }
            }
            next.add(new Entry(id, priority, provider));
            next.sort(BY_PRIORITY_DESC);
            PROVIDERS = List.copyOf(next);
        }
    }

    public static void unregisterProvider(String id) {
        if (id == null || id.isBlank()) return;
        synchronized (PROVIDERS_LOCK) {
            List<Entry> current = PROVIDERS;
            List<Entry> next = new ArrayList<>(current.size());
            boolean removed = false;
            for (Entry entry : current) {
                if (entry.id().equals(id)) {
                    removed = true;
                } else {
                    next.add(entry);
                }
            }
            if (removed) {
                PROVIDERS = List.copyOf(next);
            }
        }
    }

    public static void clearProviders() {
        synchronized (PROVIDERS_LOCK) {
            PROVIDERS = List.of();
        }
    }

    public static int providerCount() {
        return PROVIDERS.size();
    }

    /** Returns registered provider IDs in active descending priority order. */
    public static List<String> registeredProviderIds() {
        List<Entry> snapshot = PROVIDERS;
        List<String> ids = new ArrayList<>(snapshot.size());
        for (Entry entry : snapshot) {
            ids.add(entry.id());
        }
        return List.copyOf(ids);
    }

    /** Queries all registered providers lock-free in priority order and returns the first valid transform. */
    public static @Nullable SocketTransform sample(Entity entity, String socketName, float partialTick) {
        if (entity == null || socketName == null || socketName.isBlank()) {
            return null;
        }
        List<Entry> snapshot = PROVIDERS;
        float clampedTick = Float.isFinite(partialTick) ? Math.max(0.0f, Math.min(1.0f, partialTick)) : 1.0f;
        for (Entry entry : snapshot) {
            try {
                SocketTransform result = entry.provider().sampleSocket(entity, socketName, clampedTick);
                if (result != null) return result;
            } catch (Throwable ignored) {
                // Fault isolation: one optional provider failing must never break other providers or rendering.
            }
        }
        if (socketName.startsWith("create:")) return CreateStructures.socket(entity, socketName, clampedTick);
        return PlayerModelSockets.sample(entity, socketName, clampedTick);
    }
}
