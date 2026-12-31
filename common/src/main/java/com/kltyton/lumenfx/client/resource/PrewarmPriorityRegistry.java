package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import net.minecraft.resources.FileToIdConverter;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Merges and deduplicates per-namespace prewarm priority declarations from resource packs,
 * client mod registrations, and optional JVM system properties.
 */
public final class PrewarmPriorityRegistry {
    private static final Logger LOGGER = LoggerFactory.getLogger(PrewarmPriorityRegistry.class);
    private static final String SINGLE_FILE_PATH = "lumenfx/prewarm.json";
    private static final FileToIdConverter DIRECTORY_FILES = FileToIdConverter.json("lumenfx/prewarm");

    public static final PrewarmPriorityRegistry INSTANCE = new PrewarmPriorityRegistry();

    public record NamespaceBucket(
            LinkedHashSet<Identifier> materials,
            LinkedHashSet<Identifier> decalDepthMaterials,
            LinkedHashSet<Identifier> decalMaterials,
            LinkedHashSet<Identifier> effects,
            Map<Identifier, PrewarmCollisionProfile> collisionProfiles,
            LinkedHashSet<Identifier> opaqueGBufferMaterials
    ) {
        public NamespaceBucket(LinkedHashSet<Identifier> materials, LinkedHashSet<Identifier> decalDepthMaterials,
                               LinkedHashSet<Identifier> decalMaterials, LinkedHashSet<Identifier> effects,
                               Map<Identifier, PrewarmCollisionProfile> collisionProfiles) {
            this(materials, decalDepthMaterials, decalMaterials, effects, collisionProfiles, new LinkedHashSet<>());
        }

        public NamespaceBucket(LinkedHashSet<Identifier> materials, LinkedHashSet<Identifier> decalDepthMaterials,
                               LinkedHashSet<Identifier> decalMaterials, LinkedHashSet<Identifier> effects) {
            this(materials, decalDepthMaterials, decalMaterials, effects, new LinkedHashMap<>());
        }

        static NamespaceBucket empty() {
            return new NamespaceBucket(new LinkedHashSet<>(), new LinkedHashSet<>(),
                    new LinkedHashSet<>(), new LinkedHashSet<>());
        }

        NamespaceBucket copyImmutable() {
            return new NamespaceBucket(
                    new LinkedHashSet<>(materials),
                    new LinkedHashSet<>(decalDepthMaterials),
                    new LinkedHashSet<>(decalMaterials),
                    new LinkedHashSet<>(effects), Map.copyOf(collisionProfiles),
                    new LinkedHashSet<>(opaqueGBufferMaterials));
        }

        boolean isEmpty() {
            return materials.isEmpty() && decalDepthMaterials.isEmpty()
                    && decalMaterials.isEmpty() && effects.isEmpty() && collisionProfiles.isEmpty()
                    && opaqueGBufferMaterials.isEmpty();
        }
    }

    public record ResourceDeclarations(Map<String, NamespaceBucket> byNamespace) {
        public static final ResourceDeclarations EMPTY = new ResourceDeclarations(Map.of());
    }

    private final Object lock = new Object();
    private final Map<String, NamespaceBucket> registered = new TreeMap<>();
    private volatile ResourceDeclarations resourceDeclarations = ResourceDeclarations.EMPTY;

    public void registerMaterials(String namespace, Collection<Identifier> materialShaders) {
        String ns = normalizeNamespace(namespace);
        synchronized (lock) {
            var bucket = registered.computeIfAbsent(ns, ignored -> NamespaceBucket.empty());
            for (var id : materialShaders) {
                if (id != null) bucket.materials().add(id);
            }
        }
    }

    public void registerDecalDepthMaterials(String namespace, Collection<Identifier> materialShaders) {
        String ns = normalizeNamespace(namespace);
        synchronized (lock) {
            var bucket = registered.computeIfAbsent(ns, ignored -> NamespaceBucket.empty());
            for (var id : materialShaders) {
                if (id != null) bucket.decalDepthMaterials().add(id);
            }
        }
    }

    public void registerDecalMaterials(String namespace, Collection<Identifier> materialShaders) {
        String ns = normalizeNamespace(namespace);
        synchronized (lock) {
            var bucket = registered.computeIfAbsent(ns, ignored -> NamespaceBucket.empty());
            for (var id : materialShaders) {
                if (id != null) bucket.decalMaterials().add(id);
            }
        }
    }

    public void registerEffects(String namespace, Collection<Identifier> effectIds) {
        String ns = normalizeNamespace(namespace);
        synchronized (lock) {
            var bucket = registered.computeIfAbsent(ns, ignored -> NamespaceBucket.empty());
            for (var id : effectIds) {
                if (id != null) bucket.effects().add(id);
            }
        }
    }

    public void clearNamespace(String namespace) {
        String ns = normalizeNamespace(namespace);
        synchronized (lock) {
            registered.remove(ns);
        }
    }

    public void clearAllRegistered() {
        synchronized (lock) {
            registered.clear();
        }
    }

    public void replaceResourceDeclarations(ResourceDeclarations declarations) {
        resourceDeclarations = Objects.requireNonNull(declarations);
    }

    public ResourceDeclarations resourceDeclarations() {
        return resourceDeclarations;
    }

    /**
     * Resolves merged, deduplicated priority material shader IDs for particle decal receiver depth prewarm.
     * Fair round-robin interleaving across namespaces ensures one namespace cannot starve another under a
     * shared count or time budget while preserving exact declared order within each namespace.
     */
    public Set<String> resolveDecalDepthPriorities(Map<Identifier, EffectDefinition> definitions) {
        return resolvePriorities(definitions, false);
    }

    /** Resolves merged, deduplicated priority material shader IDs for decal DBuffer/Emissive/AO prewarm. */
    public Set<String> resolveDecalPriorities(Map<Identifier, EffectDefinition> definitions) {
        return resolvePriorities(definitions, true);
    }

    private Set<String> resolvePriorities(Map<Identifier, EffectDefinition> definitions, boolean decals) {
        Map<String, List<String>> perNamespace = new TreeMap<>();
        synchronized (lock) {
            for (var entry : registered.entrySet()) {
                collectNamespaceEntries(entry.getKey(), entry.getValue(), definitions, decals, perNamespace);
            }
        }
        for (var entry : resourceDeclarations.byNamespace().entrySet()) {
            collectNamespaceEntries(entry.getKey(), entry.getValue(), definitions, decals, perNamespace);
        }
        return mergeFair(perNamespace);
    }

    private static void collectNamespaceEntries(String namespace,
                                                NamespaceBucket bucket,
                                                Map<Identifier, EffectDefinition> definitions,
                                                boolean decals,
                                                Map<String, List<String>> out) {
        var list = out.computeIfAbsent(namespace, ignored -> new ArrayList<>());
        var targeted = decals ? bucket.decalMaterials() : bucket.decalDepthMaterials();
        for (var id : targeted) {
            list.add(id.toString());
        }
        for (var id : bucket.materials()) {
            list.add(id.toString());
        }
        if (definitions != null && !definitions.isEmpty()) {
            for (var effectId : bucket.effects()) {
                var effect = definitions.get(effectId);
                if (effect == null) continue;
                for (var material : effect.materials().values()) {
                    if (matchesEffectExpansion(material, decals)) {
                        list.add(material.fragmentShader().toString());
                    }
                }
            }
        }
    }

    private static boolean matchesEffectExpansion(MaterialDefinition material, boolean decals) {
        if (decals) {
            return material.decalSettings() != null;
        }
        return material.decalSettings() == null
                && !material.lightFunction()
                && material.runtimeVirtualTextureOutputs() == 0
                && material.blend() == MaterialDefinition.Blend.OPAQUE
                && material.depth().write();
    }

    /** Only opt-in shader IDs. Expanding all materials would warm combinations that never meet a GBuffer reader. */
    public Set<Identifier> resolveOpaqueGBufferPriorities() {
        var declarations = resourceDeclarations;
        if (declarations.byNamespace().isEmpty()) return Set.of();
        Map<String, List<Identifier>> byNamespace = new TreeMap<>();
        declarations.byNamespace().forEach((namespace, bucket) -> {
            if (!bucket.opaqueGBufferMaterials().isEmpty()) {
                byNamespace.put(namespace, List.copyOf(bucket.opaqueGBufferMaterials()));
            }
        });
        return byNamespace.isEmpty() ? Set.of() : mergeFair(byNamespace);
    }

    /** Preserve effect IDs for execution dry runs. Their materials alone do not warm particle simulation. */
    public Set<Identifier> resolveExecutionPriorities() {
        Map<String, List<Identifier>> perNamespace = new TreeMap<>();
        synchronized (lock) {
            registered.forEach((namespace, bucket) ->
                    perNamespace.put(namespace, new ArrayList<>(bucket.effects())));
        }
        resourceDeclarations.byNamespace().forEach((namespace, bucket) ->
                perNamespace.computeIfAbsent(namespace, ignored -> new ArrayList<>()).addAll(bucket.effects()));
        return mergeFair(perNamespace);
    }

    static <T> Set<T> mergeFair(Map<String, List<T>> perNamespace) {
        var result = new LinkedHashSet<T>();
        if (perNamespace.isEmpty()) return Collections.unmodifiableSet(result);
        var queues = new ArrayList<List<T>>(perNamespace.size());
        int maxLen = 0;
        for (var list : perNamespace.values()) {
            if (list.isEmpty()) continue;
            var deduped = new ArrayList<>(new LinkedHashSet<>(list));
            queues.add(deduped);
            if (deduped.size() > maxLen) maxLen = deduped.size();
        }
        for (int index = 0; index < maxLen; index++) {
            for (var queue : queues) {
                if (index < queue.size()) {
                    result.add(queue.get(index));
                }
            }
        }
        return Collections.unmodifiableSet(result);
    }

    /** Loads {@code assets/<ns>/lumenfx/prewarm.json} and {@code assets/<ns>/lumenfx/prewarm/*.json}. */
    public static ResourceDeclarations loadFromResources(ResourceManager resources) {
        var buckets = new TreeMap<String, NamespaceBucket>();
        for (String namespace : resources.getNamespaces()) {
            Identifier singleId = Identifier.fromNamespaceAndPath(namespace, SINGLE_FILE_PATH);
            for (Resource resource : resources.getResourceStack(singleId)) {
                readResourceInto(namespace, singleId, resource, buckets);
            }
        }
        var dirResources = DIRECTORY_FILES.listMatchingResourceStacks(resources);
        for (var entry : dirResources.entrySet()) {
            Identifier fileId = entry.getKey();
            String namespace = fileId.getNamespace();
            for (Resource resource : entry.getValue()) {
                readResourceInto(namespace, fileId, resource, buckets);
            }
        }
        var frozen = new LinkedHashMap<String, NamespaceBucket>();
        for (var entry : buckets.entrySet()) {
            if (!entry.getValue().isEmpty()) {
                frozen.put(entry.getKey(), entry.getValue().copyImmutable());
            }
        }
        return new ResourceDeclarations(Collections.unmodifiableMap(frozen));
    }

    static void parseJsonInto(String namespace, Identifier sourceId, JsonObject root,
                              Map<String, NamespaceBucket> buckets) {
        var bucket = buckets.computeIfAbsent(namespace, ignored -> NamespaceBucket.empty());
        readIdentifierArray(namespace, sourceId, root, "materials", bucket.materials());
        readIdentifierArray(namespace, sourceId, root, "decal_depth", bucket.decalDepthMaterials());
        readIdentifierArray(namespace, sourceId, root, "decals", bucket.decalMaterials());
        readIdentifierArray(namespace, sourceId, root, "effects", bucket.effects());
        readIdentifierArray(namespace, sourceId, root, "opaque_gbuffer", bucket.opaqueGBufferMaterials());
        bucket.collisionProfiles().putAll(PrewarmCollisionProfile.parse(namespace, root));
    }

    private static void readResourceInto(String namespace, Identifier sourceId, Resource resource,
                                         Map<String, NamespaceBucket> buckets) {
        try (var reader = resource.openAsReader()) {
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject()) {
                LOGGER.warn("Ignoring non-object LumenFX prewarm priority resource {}", sourceId);
                return;
            }
            parseJsonInto(namespace, sourceId, parsed.getAsJsonObject(), buckets);
        } catch (IOException | RuntimeException ex) {
            LOGGER.warn("Failed to read LumenFX prewarm priority resource {}: {}", sourceId, ex.getMessage());
        }
    }

    private static void readIdentifierArray(String defaultNamespace, Identifier sourceId,
                                            JsonObject root, String field, Set<Identifier> target) {
        JsonElement element = root.get(field);
        if (element == null || !element.isJsonArray()) return;
        for (JsonElement item : element.getAsJsonArray()) {
            if (!item.isJsonPrimitive() || !item.getAsJsonPrimitive().isString()) continue;
            String raw = item.getAsString().trim();
            if (raw.isEmpty()) continue;
            Identifier parsed = parseScopedIdentifier(defaultNamespace, raw);
            if (parsed != null) {
                target.add(parsed);
            } else {
                LOGGER.warn("Ignoring invalid identifier '{}' in LumenFX prewarm priority resource {} ({})",
                        raw, sourceId, field);
            }
        }
    }

    public static @Nullable Identifier parseScopedIdentifier(String defaultNamespace, String raw) {
        if (raw == null) return null;
        String trimmed = raw.trim();
        if (trimmed.isEmpty()) return null;
        if (trimmed.indexOf(':') >= 0) {
            return Identifier.tryParse(trimmed);
        }
        return Identifier.tryBuild(defaultNamespace, trimmed);
    }

    public static Set<String> parsePropertyList(@Nullable String propertyValue) {
        var out = new LinkedHashSet<String>();
        if (propertyValue == null || propertyValue.isBlank()) return out;
        for (String token : propertyValue.split(",")) {
            String trimmed = token.trim();
            if (!trimmed.isEmpty()) out.add(trimmed);
        }
        return out;
    }

    private static String normalizeNamespace(String namespace) {
        Objects.requireNonNull(namespace, "namespace");
        String trimmed = namespace.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Prewarm priority namespace cannot be blank");
        return trimmed;
    }
}
