package com.kltyton.lumenfx.client.compat.vibrant;

import static org.junit.jupiter.api.Assertions.*;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.EffectDefinition;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

class VibrantVisualsCompatTest {

    @AfterEach
    void reset() {
        VibrantVisualsCompat.setHostVibrantModeDetected(false);
    }

    @Test
    void parsesMersTextureSetAndMergesIntoEffectJsonMaterial() {
        String textureSetJson = """
                {
                  "format_version": "1.21.30",
                  "minecraft:texture_set": {
                    "color": "arcane_spark",
                    "metalness_emissive_roughness_subsurface": [128, 255, 64, 32],
                    "normal": "arcane_spark_normal"
                  }
                }
                """;
        VibrantTextureSet set = VibrantTextureSetLoader.parse(textureSetJson);
        assertEquals("1.21.30", set.formatVersion());
        assertTrue(set.hasEmissive());
        assertTrue(set.hasSubsurface());
        assertEquals(0.502f, set.metalness(), 0.01f);
        assertEquals(1.0f, set.emissive(), 0.01f);
        assertEquals(0.251f, set.roughness(), 0.01f);

        int flags = VibrantVisualsCompat.surfaceFeatureFlags(set);
        assertTrue((flags & VibrantVisualsCompat.SURFACE_FLAG_MER) != 0);
        assertTrue((flags & VibrantVisualsCompat.SURFACE_FLAG_MERS_SUBSURFACE) != 0);
        assertTrue((flags & VibrantVisualsCompat.SURFACE_FLAG_NORMAL) != 0);
        assertTrue((flags & VibrantVisualsCompat.SURFACE_FLAG_HDR_EMISSIVE) != 0);

        Identifier setId = Identifier.parse("demo:textures/particle/arcane_spark.texture_set.json");
        var merged = VibrantMaterialBridge.applyToMaterialJson(
                JsonParser.parseString("{\"blend\":\"additive\"}").getAsJsonObject(), set, setId);
        assertEquals("demo:textures/particle/arcane_spark.png",
                merged.getAsJsonObject("textures").get("Sampler0").getAsString());
        assertEquals("demo:textures/particle/arcane_spark_normal.png",
                merged.getAsJsonObject("textures").get("LfxVibrantNormal").getAsString());
        assertTrue(merged.get("hdr").getAsBoolean());

        String effectJson = """
                {
                  "format_version": 1,
                  "materials": {
                    "vibrant_spark": {
                      "blend": "additive",
                      "vibrant_texture_set": {
                        "format_version": "1.21.30",
                        "minecraft:texture_set": {
                          "metalness_emissive_roughness": [0, 200, 128]
                        }
                      }
                    }
                  },
                  "emitters": [
                    {
                      "name": "sparks",
                      "renderer": "sprite",
                      "material": "vibrant_spark",
                      "duration": 2.0,
                      "loop": true,
                      "max_particles": 16,
                      "rate": 8.0,
                      "lifetime": 0.5,
                      "width": 0.2,
                      "height": 0.2,
                      "color": [1.0, 0.8, 0.4, 1.0]
                    }
                  ]
                }
                """;
        EffectDefinition def = EffectJson.read(JsonParser.parseString(effectJson).getAsJsonObject());
        var mat = def.materials().get("vibrant_spark");
        assertNotNull(mat);
        assertTrue(mat.parameters()[1] > 2.5f, "Expected emissive scale propagated from Vibrant MER");
        assertEquals(0.502f, mat.parameters()[2], 0.02f);

        VibrantVisualsCompat.setHostVibrantModeDetected(true);
        assertEquals(ColourEncoding.LINEAR, VibrantVisualsCompat.effectiveColourEncoding());
    }
}
