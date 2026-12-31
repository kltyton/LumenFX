package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.VfxPrewarmPriorities;
import com.kltyton.lumenfx.effect.EffectDefinition;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PrewarmPriorityRegistryTest {

    @Test
    void mergesExecutionIdsFairlyAndKeepsRegisteredPrioritiesAcrossReload() {
        var registry = PrewarmPriorityRegistry.INSTANCE;
        var hit = Identifier.fromNamespaceAndPath("alpha", "combat/hit");
        var follow = Identifier.fromNamespaceAndPath("alpha", "combat/follow");
        var light = Identifier.fromNamespaceAndPath("beta", "flares");
        VfxPrewarmPriorities.registerEffects("alpha", List.of(hit, hit));
        var buckets = new TreeMap<String, PrewarmPriorityRegistry.NamespaceBucket>();
        PrewarmPriorityRegistry.parseJsonInto("alpha", Identifier.fromNamespaceAndPath("alpha", "lumenfx/prewarm.json"),
                JsonParser.parseString("""
                        {"effects":["combat/hit", "combat/follow"]}
                        """).getAsJsonObject(), buckets);
        PrewarmPriorityRegistry.parseJsonInto("beta", Identifier.fromNamespaceAndPath("beta", "lumenfx/prewarm.json"),
                JsonParser.parseString("""
                        {"effects":["flares"], "materials":["particles/other"]}
                        """).getAsJsonObject(), buckets);
        registry.replaceResourceDeclarations(new PrewarmPriorityRegistry.ResourceDeclarations(buckets));
        assertEquals(List.of(hit, light, follow), List.copyOf(registry.resolveExecutionPriorities()));
        registry.replaceResourceDeclarations(PrewarmPriorityRegistry.ResourceDeclarations.EMPTY);
        assertEquals(List.of(hit), List.copyOf(registry.resolveExecutionPriorities()));
        VfxPrewarmPriorities.clearNamespace("alpha");
        assertTrue(registry.resolveExecutionPriorities().isEmpty());
    }

    @AfterEach
    void cleanup() {
        PrewarmPriorityRegistry.INSTANCE.clearAllRegistered();
        PrewarmPriorityRegistry.INSTANCE.replaceResourceDeclarations(PrewarmPriorityRegistry.ResourceDeclarations.EMPTY);
    }

    @Test
    void mergesNamespacesFairlyDeduplicatesAndExpandsEffects() {
        var effectId = Identifier.fromNamespaceAndPath("alpha", "combat/hit");
        EffectDefinition effect = EffectJson.read(JsonParser.parseString("""
                {
                  "materials": {
                    "material_0": {
                      "fragment_shader": "alpha:lumenfx/combat/hit/material_0",
                      "blend": "opaque",
                      "depth_test": true,
                      "depth_write": true
                    },
                    "material_2": {
                      "fragment_shader": "alpha:lumenfx/combat/hit/material_2",
                      "blend": "alpha",
                      "depth_test": false,
                      "depth_write": false,
                      "decal": {
                        "outputs": 9,
                        "blend": "translucent"
                      }
                    }
                  },
                  "emitters": [
                    {
                      "name": "debris",
                      "renderer": "sprite",
                      "material": "material_0",
                      "lifetime": 1.0,
                      "rate": 1.0
                    }
                  ]
                }
                """).getAsJsonObject());

        var buckets = new TreeMap<String, PrewarmPriorityRegistry.NamespaceBucket>();
        var alphaJson = JsonParser.parseString("""
                {
                  "materials": ["lumenfx/a1", "alpha:lumenfx/a2", "alpha:lumenfx/a1"],
                  "effects": ["combat/hit"]
                }
                """).getAsJsonObject();
        var betaJson = JsonParser.parseString("""
                {
                  "decal_depth": ["lumenfx/b1", "lumenfx/b2"],
                  "decals": ["lumenfx/b_decal"]
                }
                """).getAsJsonObject();
        PrewarmPriorityRegistry.parseJsonInto("alpha", Identifier.fromNamespaceAndPath("alpha", "lumenfx/prewarm.json"), alphaJson, buckets);
        PrewarmPriorityRegistry.parseJsonInto("beta", Identifier.fromNamespaceAndPath("beta", "lumenfx/prewarm.json"), betaJson, buckets);
        PrewarmPriorityRegistry.INSTANCE.replaceResourceDeclarations(new PrewarmPriorityRegistry.ResourceDeclarations(buckets));

        var depthOrder = List.copyOf(PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(Map.of(effectId, effect)));
        // Fair round-robin across alpha and beta; duplicates removed; effect expands to opaque receiver material_0 only.
        assertEquals(List.of(
                "alpha:lumenfx/a1",
                "beta:lumenfx/b1",
                "alpha:lumenfx/a2",
                "beta:lumenfx/b2",
                "alpha:lumenfx/combat/hit/material_0"
        ), depthOrder);

        var decalOrder = List.copyOf(PrewarmPriorityRegistry.INSTANCE.resolveDecalPriorities(Map.of(effectId, effect)));
        // Effect expands to decal material_2 only for the decal bucket.
        assertEquals(List.of(
                "alpha:lumenfx/a1",
                "beta:lumenfx/b_decal",
                "alpha:lumenfx/a2",
                "alpha:lumenfx/combat/hit/material_2"
        ), decalOrder);
    }

    @Test
    void apiRegistrationsPersistAcrossResourceReloadAndIgnoreInvalidResourceEntries() {
        VfxPrewarmPriorities.registerMaterial("mod_a", Identifier.fromNamespaceAndPath("mod_a", "lumenfx/api_mat"));
        var buckets = new TreeMap<String, PrewarmPriorityRegistry.NamespaceBucket>();
        var json = JsonParser.parseString("""
                {
                  "materials": ["valid_path", "INVALID:::ID", ""]
                }
                """).getAsJsonObject();
        PrewarmPriorityRegistry.parseJsonInto("mod_a", Identifier.fromNamespaceAndPath("mod_a", "lumenfx/prewarm.json"), json, buckets);
        PrewarmPriorityRegistry.INSTANCE.replaceResourceDeclarations(new PrewarmPriorityRegistry.ResourceDeclarations(buckets));

        assertEquals(List.of("mod_a:lumenfx/api_mat", "mod_a:valid_path"),
                List.copyOf(PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(Map.of())));

        // Reloading with empty resource declarations keeps API registrations intact.
        PrewarmPriorityRegistry.INSTANCE.replaceResourceDeclarations(PrewarmPriorityRegistry.ResourceDeclarations.EMPTY);
        assertEquals(List.of("mod_a:lumenfx/api_mat"),
                List.copyOf(PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(Map.of())));

        VfxPrewarmPriorities.clearNamespace("mod_a");
        assertTrue(PrewarmPriorityRegistry.INSTANCE.resolveDecalDepthPriorities(Map.of()).isEmpty());
    }
}
