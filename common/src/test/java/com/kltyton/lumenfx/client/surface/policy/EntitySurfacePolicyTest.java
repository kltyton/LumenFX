package com.kltyton.lumenfx.client.surface.policy;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays;
import com.kltyton.lumenfx.api.client.surface.SurfaceBlockMergeConfig;
import com.kltyton.lumenfx.client.surface.profile.EntitySurfaceProfileRegistry;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class EntitySurfacePolicyTest {
    private static final String PLAYER = "minecraft:player";
    private static final String CONFIG_TEMPLATE = """
            {"mode":"%s","types":%s,"entities":%s}
            """;

    @Test
    void weatherFallbackRespectsPlayerAndAuthorSelection(@TempDir Path gameDirectory) throws Exception {
        var policy = new EntitySurfacePolicy();
        var type = IdentifierForTest.id(PLAYER);
        var player = UUID.fromString("00000000-0000-0000-0000-000000000012");
        assertFalse(policy.allows(type, player, false));
        policy.setEnvironmentFallback(true);
        assertTrue(policy.mayGenerateFallback());
        assertTrue(policy.allows(type, player, false));
        policy.setApiEntityRule(player, false);
        assertFalse(policy.allows(type, player, false));
        policy.setApiEntityRule(player, null);
        policy.setApiGlobal(false);
        assertFalse(policy.allows(type, player, false));
        policy.setApiGlobal(null);
        for (String mode : new String[]{"SELECTED", "OFF"}) {
            writeConfig(gameDirectory, mode, "{}", "{}");
            policy.reload(gameDirectory);
            assertFalse(policy.allows(type, player, false));
        }
        writeConfig(gameDirectory, "DEFAULT", "{}", "{}");
        policy.reload(gameDirectory);
        policy.setEnvironmentFallback(false);
        assertFalse(policy.mayGenerateFallback());
        assertFalse(policy.allows(type, player, false));
        assertTrue(policy.allows(type, player, true));
    }

    @Test
    void appliesHardOffThenUserUuidTypeAndModePrecedence(@TempDir Path gameDirectory) throws Exception {
        EntitySurfacePolicy policy = new EntitySurfacePolicy();
        UUID selected = UUID.fromString("a0000000-0000-0000-0000-000000000001");
        UUID excluded = UUID.fromString("a0000000-0000-0000-0000-000000000002");
        writeConfig(gameDirectory, "ALL", "{\"*\":false,\"minecraft:player\":true}",
                "{\"" + selected + "\":false,\"" + excluded + "\":true}");
        policy.reload(gameDirectory);

        assertFalse(policy.allows(IdentifierForTest.id(PLAYER), selected, false), "UUID exclusion outranks type and ALL");
        assertTrue(policy.allows(IdentifierForTest.id(PLAYER), excluded, false), "UUID inclusion outranks type exclusion");
        assertTrue(policy.allows(IdentifierForTest.id(PLAYER), null, false), "exact type inclusion outranks wildcard and ALL");
        assertFalse(policy.allows(IdentifierForTest.id("minecraft:zombie"), null, true), "wildcard type exclusion outranks ALL and authored profile");

        writeConfig(gameDirectory, "OFF", "{\"*\":true}", "{\"" + excluded + "\":true}");
        policy.reload(gameDirectory);
        assertFalse(policy.allows(IdentifierForTest.id(PLAYER), excluded, true), "OFF is a hard stop");
        assertTrue(policy.isForcedOff());
    }

    @Test
    void apiRulesFollowUserModeAndAuthoredProfilePrecedence(@TempDir Path gameDirectory) throws Exception {
        EntitySurfacePolicy policy = new EntitySurfacePolicy();
        UUID entity = UUID.fromString("b0000000-0000-0000-0000-000000000001");
        writeConfig(gameDirectory, "DEFAULT", "{}", "{}");
        policy.reload(gameDirectory);
        policy.setApiGlobal(false);
        policy.setApiTypeRule("minecraft:*", true);
        policy.setApiEntityRule(entity, false);
        assertFalse(policy.allows(IdentifierForTest.id(PLAYER), entity, true), "API UUID exclusion outranks API type/global and authored");
        assertTrue(policy.allows(IdentifierForTest.id(PLAYER), null, false), "API type inclusion outranks API global");
        assertFalse(policy.allows(IdentifierForTest.id("mod:creature"), null, true), "API global exclusion outranks authored profile");

        writeConfig(gameDirectory, "SELECTED", "{\"minecraft:player\":false}", "{}");
        policy.reload(gameDirectory);
        assertFalse(policy.allows(IdentifierForTest.id(PLAYER), null, true), "explicit SELECTED mode outranks API opt-ins and authored profiles");
        assertFalse(policy.mayGenerateFallback());
    }

    @Test
    void missingConfigCreatesDefaultWithoutDiscardingApiState(@TempDir Path gameDirectory) {
        EntitySurfacePolicy policy = new EntitySurfacePolicy();
        policy.setApiGlobal(true);
        policy.reload(gameDirectory);
        Path config = gameDirectory.resolve("config/lumenfx/entity-surfaces.json");
        assertTrue(Files.isRegularFile(config));
        assertTrue(policy.allows(IdentifierForTest.id("mod:creature"), null, false));
        assertTrue(policy.mayGenerateFallback());
    }

    @Test
    void malformedConfigRetainsLastGoodSnapshot(@TempDir Path gameDirectory) throws Exception {
        EntitySurfacePolicy policy = new EntitySurfacePolicy();
        writeConfig(gameDirectory, "SELECTED", "{\"minecraft:player\":true}", "{}");
        policy.reload(gameDirectory);
        long goodRevision = policy.revision();
        Files.writeString(gameDirectory.resolve("config/lumenfx/entity-surfaces.json"), "{\"mode\":17}");
        policy.reload(gameDirectory);
        assertEquals(goodRevision, policy.revision());
        assertTrue(policy.allows(IdentifierForTest.id(PLAYER), null, false));
        assertFalse(policy.allows(IdentifierForTest.id("mod:creature"), null, true));
    }

    @Test
    void batchApiRulesArePublishedTogether() {
        EntitySurfacePolicy policy = new EntitySurfacePolicy();
        UUID a = UUID.fromString("c0000000-0000-0000-0000-000000000001");
        UUID b = UUID.fromString("c0000000-0000-0000-0000-000000000002");
        policy.setApiTypeRules(Map.of("minecraft:*", true, "mod:creature", false));
        policy.setApiEntityRules(Map.of(a, true, b, false));
        assertTrue(policy.allows(IdentifierForTest.id(PLAYER), null, false));
        assertFalse(policy.allows(IdentifierForTest.id("mod:creature"), null, false));
        assertTrue(policy.allows(null, a, false));
        assertFalse(policy.allows(null, b, false));
    }

    @Test
    void cachedAuthoredMatchTracksRegistryChangesAndKeepsPlayerRulesLive() {
        var type = IdentifierForTest.id(PLAYER);
        var texture = IdentifierForTest.id("surface_test:private_skin");
        var id = IdentifierForTest.id("surface_test:cloth");
        UUID wearer = UUID.randomUUID();
        var profile = EntitySurfaceProfile.builder(id).addTexture(texture).addPlayerName("Aria").build();
        EntitySurfacePolicy policy = EntitySurfacePolicy.instance();
        try {
            assertNull(EntitySurfaceProfileRegistry.resolve(type, texture, "Aria", wearer));
            EntitySurfaceProfileRegistry.registerProgrammatic(profile);
            assertEquals(profile, EntitySurfaceProfileRegistry.resolve(type, texture, "Aria", wearer).profile());
            assertNull(EntitySurfaceProfileRegistry.resolve(type, texture, "Other", wearer));
            policy.setApiEntityRule(wearer, false);
            assertNull(EntitySurfaceProfileRegistry.resolve(type, texture, "Aria", wearer));
            policy.setApiEntityRule(wearer, true);
            assertEquals(profile, EntitySurfaceProfileRegistry.resolve(type, texture, "Aria", wearer).profile());
            EntitySurfaceProfileRegistry.unregisterProgrammatic(id);
            assertEquals(EntitySurfaceProfileRegistry.UNIVERSAL_ID,
                    EntitySurfaceProfileRegistry.resolve(type, texture, "Aria", wearer).profile().id());
        } finally {
            EntitySurfaceProfileRegistry.unregisterProgrammatic(id);
            policy.setApiEntityRule(wearer, null);
        }
    }

    @Test
    void normalAtlasFollowsMergeOverrideAndNativePreference() {
        var id = IdentifierForTest.id("surface_test:coat");
        var albedo = IdentifierForTest.id("surface_test:atlas");
        var base = IdentifierForTest.id("surface_test:base_normal");
        var connected = IdentifierForTest.id("surface_test:connected_normal");
        var nativeMap = IdentifierForTest.id("surface_test:pack_normal");
        var profile = EntitySurfaceProfile.builder(id).normalMap(base).connectedNormalMap(connected)
                .blockMerge(SurfaceBlockMergeConfig.DEFAULT_ENABLED).build();
        var nativeProfile = EntitySurfaceProfile.builder(id).normalMap(base).connectedNormalMap(connected)
                .addNativeLabPbrMaps(albedo, nativeMap, null).preferNativeLabPbr(true)
                .blockMerge(SurfaceBlockMergeConfig.DEFAULT_ENABLED).build();
        try {
            assertEquals(connected, profile.normalMapFor(albedo, EntitySurfaceOverlays.resolveEffectiveBlockMerge(profile)));
            EntitySurfaceOverlays.setBlockMergeOverride(id, SurfaceBlockMergeConfig.DISABLED);
            assertEquals(base, profile.normalMapFor(albedo, EntitySurfaceOverlays.resolveEffectiveBlockMerge(profile)));
            assertEquals(nativeMap, nativeProfile.normalMapFor(albedo, EntitySurfaceOverlays.resolveEffectiveBlockMerge(nativeProfile)));
            EntitySurfaceOverlays.setBlockMergeOverride(id, SurfaceBlockMergeConfig.DEFAULT_ENABLED);
            assertEquals(connected, profile.normalMapFor(albedo, EntitySurfaceOverlays.resolveEffectiveBlockMerge(profile)));
            assertEquals(nativeMap, nativeProfile.normalMapFor(albedo, EntitySurfaceOverlays.resolveEffectiveBlockMerge(nativeProfile)));
        } finally {
            EntitySurfaceOverlays.setBlockMergeOverride(id, null);
        }
    }

    private static void writeConfig(Path gameDirectory, String mode, String types, String entities) throws Exception {
        Path file = gameDirectory.resolve("config/lumenfx/entity-surfaces.json");
        Files.createDirectories(file.getParent());
        Files.writeString(file, CONFIG_TEMPLATE.formatted(mode, types, entities));
    }

    /** Keeps the policy tests focused on matching semantics without Minecraft registries. */
    private static final class IdentifierForTest {
        static net.minecraft.resources.Identifier id(String value) {
            return net.minecraft.resources.Identifier.parse(value);
        }
    }
}
