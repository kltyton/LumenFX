package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonParser;
import java.util.TreeMap;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PrewarmCollisionProfileTest {
    private static final String GROUP = """
            {"collision_queries":[{"effects":["a","mod:b"],"channels":{
                "4":"VISUAL_WATER","15":"TERRAIN","20":"TERRAIN_WATER"}}]}
            """;

    @Test
    void appliesOnlyToNamedEffectsAndRetainsFluidRules() {
        var buckets = new TreeMap<String, PrewarmPriorityRegistry.NamespaceBucket>();
        PrewarmPriorityRegistry.parseJsonInto("mod", Identifier.fromNamespaceAndPath("mod","lumenfx/prewarm.json"),
                JsonParser.parseString(GROUP).getAsJsonObject(), buckets);
        var bucket = buckets.get("mod").copyImmutable();
        assertFalse(bucket.isEmpty());
        assertEquals(2, bucket.collisionProfiles().size());
        var channels = bucket.collisionProfiles().get(Identifier.fromNamespaceAndPath("mod", "a")).channels();
        assertEquals(ClipContext.Block.VISUAL, channels.get(4).shape(true));
        assertEquals(ClipContext.Fluid.WATER, channels.get(4).fluid());
        assertEquals(ClipContext.Block.OUTLINE, channels.get(15).shape(true));
        assertEquals(ClipContext.Fluid.NONE, channels.get(15).fluid());
        assertEquals(ClipContext.Block.COLLIDER, channels.get(20).shape(false));
        assertEquals(ClipContext.Fluid.WATER, channels.get(20).fluid());
        assertNull(channels.get(21));
    }

    @Test
    void noCrossNamespaceOrUnknownShape() {
        for (String invalid : new String[]{GROUP.replace("mod:b", "other:b"), GROUP.replace("TERRAIN_WATER","BAD")}) {
            assertThrows(IllegalArgumentException.class,
                    () -> PrewarmCollisionProfile.parse("mod", JsonParser.parseString(invalid).getAsJsonObject()));
        }
    }
}
