package com.kltyton.lumenfx.api.client.attachment;

import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CopyOnWriteArrayList;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/**
 * Unified zero-hard-dependency Bone Socket & Final Pose Query SPI (C11/C12/L48).
 *
 * <p>Allows optional sibling runtimes (such as KBR Lite, PALMore, AnimCue, or custom animation mods)
 * to register authoritative final-pose socket providers in Minecraft right-handed world meters
 * (Y-up, unit quaternion {@code (x, y, z, w)}). LumenFX queries registered providers in descending
 * priority order before falling back to reflective bridges.</p>
 */
public final class VfxBoneSocketRegistry {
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
            worldRotation = new Quaternionf(worldRotation).normalize();
        }

        public SocketTransform(Vec3 worldPosition, Quaternionf worldRotation) {
            this(worldPosition, worldRotation, 1.0f, 1.0f, 1.0f, null);
        }

        public Quaternionf rotationCopy() {
            return new Quaternionf(worldRotation);
        }
    }

    /** Optional cross-library bone/socket pose provider (C11/C12). */
    @FunctionalInterface
    public interface BoneSocketProvider {
        @Nullable SocketTransform sampleSocket(Entity entity, String socketName, float partialTick);
    }

    private record Entry(String id, int priority, BoneSocketProvider provider) { }

    private static final List<Entry> PROVIDERS = new CopyOnWriteArrayList<>();

    private VfxBoneSocketRegistry() { }

    /** Registers or replaces a named socket provider; higher {@code priority} takes precedence. */
    public static void registerProvider(String id, int priority, BoneSocketProvider provider) {
        if (id == null || id.isBlank()) throw new IllegalArgumentException("Provider id must not be blank");
        Objects.requireNonNull(provider, "provider");
        PROVIDERS.removeIf(entry -> entry.id().equals(id));
        PROVIDERS.add(new Entry(id, priority, provider));
        PROVIDERS.sort(Comparator.comparingInt(Entry::priority).reversed().thenComparing(Entry::id));
    }

    public static void unregisterProvider(String id) {
        if (id == null || id.isBlank()) return;
        PROVIDERS.removeIf(entry -> entry.id().equals(id));
    }

    public static void clearProviders() {
        PROVIDERS.clear();
    }

    public static int providerCount() {
        return PROVIDERS.size();
    }

    /** Returns registered provider IDs in active descending priority order. */
    public static List<String> registeredProviderIds() {
        return PROVIDERS.stream().map(Entry::id).toList();
    }

    /** Queries all registered providers in priority order and returns the first valid world-space socket transform. */
    public static @Nullable SocketTransform sample(Entity entity, String socketName, float partialTick) {
        if (entity == null || socketName == null || socketName.isBlank() || PROVIDERS.isEmpty()) {
            return null;
        }
        float clampedTick = Float.isFinite(partialTick) ? Math.max(0.0f, Math.min(1.0f, partialTick)) : 1.0f;
        for (Entry entry : PROVIDERS) {
            try {
                SocketTransform result = entry.provider().sampleSocket(entity, socketName, clampedTick);
                if (result != null) return result;
            } catch (Throwable ignored) {
                // Fault isolation: one optional provider failing must never break other providers or rendering.
            }
        }
        return null;
    }
}
