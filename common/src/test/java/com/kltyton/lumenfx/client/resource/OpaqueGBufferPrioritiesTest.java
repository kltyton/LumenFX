package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonParser;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class OpaqueGBufferPrioritiesTest {
    private static void parse(Map<String, PrewarmPriorityRegistry.NamespaceBucket> buckets,
                              String namespace, String json) {
        PrewarmPriorityRegistry.parseJsonInto(namespace,
                Identifier.fromNamespaceAndPath(namespace, "lumenfx/prewarm.json"),
                JsonParser.parseString(json).getAsJsonObject(), buckets);
    }

    @Test
    void explicitOnlyWithStableNamespaceAndStackOrder() {
        var registry = new PrewarmPriorityRegistry();
        var groups = new TreeMap<String, PrewarmPriorityRegistry.NamespaceBucket>();
        parse(groups, "bravo", """
                {"opaque_gbuffer":["gfx/y", "alpha:gfx/x", "gfx/z"]}
                """);
        parse(groups, "alpha", """
                {"opaque_gbuffer":["gfx/x", "gfx/x", "gfx/b"], "materials":["gfx/other"]}
                """);
        parse(groups, "alpha", """
                {"opaque_gbuffer":["alpha:gfx/b", "gfx/c"], "effects":["combat/debris"]}
                """);
        registry.replaceResourceDeclarations(new PrewarmPriorityRegistry.ResourceDeclarations(groups));
        assertEquals(List.of("alpha:gfx/x", "bravo:gfx/y", "alpha:gfx/b", "alpha:gfx/c", "bravo:gfx/z"),
                registry.resolveOpaqueGBufferPriorities().stream().map(Identifier::toString).toList());
        assertEquals(List.of("alpha:gfx/other"), List.copyOf(registry.resolveDecalDepthPriorities(Map.of())));
        assertEquals(List.of("alpha:gfx/other"), List.copyOf(registry.resolveDecalPriorities(Map.of())));
        assertEquals(List.of("alpha:combat/debris"),
                registry.resolveExecutionPriorities().stream().map(Identifier::toString).toList());
        assertThrows(UnsupportedOperationException.class, () -> registry.resolveOpaqueGBufferPriorities().clear());
    }

    @Test
    void standaloneBucketSurvivesFreezeAndIsRemovedOnNextReload() {
        var registry = new PrewarmPriorityRegistry();
        var groups = new TreeMap<String, PrewarmPriorityRegistry.NamespaceBucket>();
        parse(groups, "alpha", """
                {"opaque_gbuffer":["gfx/a"]}
                """);
        var bucket = groups.get("alpha");
        assertFalse(bucket.isEmpty());
        var copy = bucket.copyImmutable();
        bucket.opaqueGBufferMaterials().clear();
        assertTrue(bucket.isEmpty());
        assertFalse(copy.isEmpty());
        registry.replaceResourceDeclarations(new PrewarmPriorityRegistry.ResourceDeclarations(Map.of("alpha", copy)));
        assertEquals(1, registry.resolveOpaqueGBufferPriorities().size());
        registry.replaceResourceDeclarations(PrewarmPriorityRegistry.ResourceDeclarations.EMPTY);
        assertTrue(registry.resolveOpaqueGBufferPriorities().isEmpty());
    }

    @Test
    void malformedMissingAndLegacyInputsDoNotQueueJobs() {
        var registry = new PrewarmPriorityRegistry();
        var groups = new TreeMap<String, PrewarmPriorityRegistry.NamespaceBucket>();
        parse(groups, "alpha", """
                {"opaque_gbuffer":[null, "  ", true,{}, ["gfx/a"], "bad path", 5],"decal_depth":["gfx/a"]}
                """);
        parse(groups, "bravo", """
                {"opaque_gbuffer":"gfx/z","decals":["gfx/z"],"materials":["gfx/q"]}
                """);
        parse(groups, "charlie", """
                {"effects":["combat/debris"]}
                """);
        var oldFour = new PrewarmPriorityRegistry.NamespaceBucket(new LinkedHashSet<>(), new LinkedHashSet<>(),
                new LinkedHashSet<>(), new LinkedHashSet<>());
        var oldFive = new PrewarmPriorityRegistry.NamespaceBucket(new LinkedHashSet<>(), new LinkedHashSet<>(),
                new LinkedHashSet<>(), new LinkedHashSet<>(), new LinkedHashMap<>());
        groups.put("delta", oldFour);
        groups.put("echo", oldFive);
        registry.registerMaterials("alpha", List.of(Identifier.fromNamespaceAndPath("alpha", "gfx/material")));
        registry.replaceResourceDeclarations(new PrewarmPriorityRegistry.ResourceDeclarations(groups));
        assertTrue(registry.resolveOpaqueGBufferPriorities().isEmpty());
        assertTrue(oldFour.isEmpty());
        assertTrue(oldFive.isEmpty());
    }
}
