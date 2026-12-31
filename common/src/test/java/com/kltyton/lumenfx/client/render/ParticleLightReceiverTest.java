package com.kltyton.lumenfx.client.render;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ParticleLightReceiverTest {
    private static MaterialDefinition receiver(String fields) {
        return EffectJson.read(JsonParser.parseString("""
                { "format_version": 1,
                  "materials": { "m": { %s } },
                  "emitters": [{ "name":"source", "renderer":"sprite", "material":"m", "rate":0, "lifetime":1 }]
                }
                """.formatted(fields)).getAsJsonObject()).materials().get("m");
    }

    @Test
    void unlitOpaqueGeometryStillSuppliesTheNativeLightingAttachment() {
        assertTrue(EffectGpuRenderer.plainOpaqueLightReceiver(receiver("\"blend\":\"opaque\"")));
        assertFalse(EffectGpuRenderer.plainOpaqueLightReceiver(receiver("\"blend\":\"alpha\"")));
        assertFalse(EffectGpuRenderer.plainOpaqueLightReceiver(receiver("\"blend\":\"opaque\",\"depth_write\":false")));
        assertFalse(EffectGpuRenderer.plainOpaqueLightReceiver(receiver("\"blend\":\"opaque\",\"depth_compare\":\"never\"")));
    }
}
