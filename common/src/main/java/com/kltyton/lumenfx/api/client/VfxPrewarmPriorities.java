package com.kltyton.lumenfx.api.client;

import com.kltyton.lumenfx.client.resource.PrewarmPriorityRegistry;
import java.util.Collection;
import java.util.List;
import net.minecraft.resources.Identifier;

/**
 * Client-side registration API allowing mods to declare priority prewarm effects and materials
 * scoped to their own namespace, without requiring players to pass global JVM flags.
 *
 * <p>Mods may alternatively declare priorities declaratively via resource pack files at
 * {@code assets/<namespace>/lumenfx/prewarm.json} or {@code assets/<namespace>/lumenfx/prewarm/*.json}.
 * Declarations from all namespaces, resource packs, API registrations, and optional JVM overrides are
 * merged fairly, deduplicated, and strictly bounded by LumenFX prewarm count and time budgets.</p>
 */
public final class VfxPrewarmPriorities {
    public static void registerMaterial(String namespace, Identifier materialShader) {
        PrewarmPriorityRegistry.INSTANCE.registerMaterials(namespace, List.of(materialShader));
    }

    public static void registerMaterials(String namespace, Collection<Identifier> materialShaders) {
        PrewarmPriorityRegistry.INSTANCE.registerMaterials(namespace, materialShaders);
    }

    public static void registerDecalDepthMaterial(String namespace, Identifier materialShader) {
        PrewarmPriorityRegistry.INSTANCE.registerDecalDepthMaterials(namespace, List.of(materialShader));
    }

    public static void registerDecalDepthMaterials(String namespace, Collection<Identifier> materialShaders) {
        PrewarmPriorityRegistry.INSTANCE.registerDecalDepthMaterials(namespace, materialShaders);
    }

    public static void registerDecalMaterial(String namespace, Identifier materialShader) {
        PrewarmPriorityRegistry.INSTANCE.registerDecalMaterials(namespace, List.of(materialShader));
    }

    public static void registerDecalMaterials(String namespace, Collection<Identifier> materialShaders) {
        PrewarmPriorityRegistry.INSTANCE.registerDecalMaterials(namespace, materialShaders);
    }

    public static void registerEffect(String namespace, Identifier effectId) {
        PrewarmPriorityRegistry.INSTANCE.registerEffects(namespace, List.of(effectId));
    }

    public static void registerEffects(String namespace, Collection<Identifier> effectIds) {
        PrewarmPriorityRegistry.INSTANCE.registerEffects(namespace, effectIds);
    }

    public static void clearNamespace(String namespace) {
        PrewarmPriorityRegistry.INSTANCE.clearNamespace(namespace);
    }
}
