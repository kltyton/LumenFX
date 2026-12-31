package com.kltyton.lumenfx.client.render.hdr;

import com.google.gson.JsonParser;
import com.google.gson.JsonParseException;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.HighlightMapping;
import com.kltyton.lumenfx.effect.RenderSettings;
import com.kltyton.lumenfx.effect.render.light.ParticleLight;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class LocalHighlightMappingTest {

    @Test
    void softShoulderSeparatesNeutralPeaksAndKeepsTheSurvivingScene() {
        String json = """
                {"format_version":1, "render":{"highlight_mapping":"soft_shoulder"},
                 "materials":{"m":{"blend":"additive"}},
                 "emitters":[{"name":"e","renderer":"sprite","material":"m","rate":1,"lifetime":1}]}
                """;
        var settings = EffectJson.read(JsonParser.parseString(json).getAsJsonObject()).renderSettings();
        assertTrue(settings.hdr());
        assertEquals(HighlightMapping.Mode.SOFT_SHOULDER, settings.highlightMapping().mode());
        var selected = new HighlightMapping(settings.highlightMapping().mode(), 0.5f, 0.4f);
        assertNotEquals(HighlightMapping.SUPERWHITE.pipelineSuffix(), selected.pipelineSuffix());
        assertArrayEquals(new float[] {0.6f, 0.3f, 0.5f}, selected.mapLinear(0.6f, 0.3f, 0.5f), 0f);
        assertArrayEquals(new float[] {4f, 0.8f, 0.1f},
                selected.compositeLocalLinear(4f, 0.8f, 0.1f, 0f, 0f, 0f, 1f, 1f, 1f, 1f), 0f);
        float previous = 0f;
        for (int i = 1; i <= 2048; i++) {
            float input = i / 128.0f;
            float[] mapped = selected.mapLinear(input, input, input);
            assertTrue(mapped[0] > previous && mapped[0] < 1.0f);
            assertEquals(mapped[0], mapped[1], 0f);
            assertEquals(mapped[0], mapped[2], 0f);
            previous = mapped[0];
        }
        float[] edge = selected.compositeLocalLinear(1.2f, 0.92f, 0.8f,
                0.001f, 0f, 0f, 1f, 1f, 1f, 1f);
        assertArrayEquals(new float[] {1.2f, 0.92f, 0.8f}, edge, 1e-6f);
        float[] smoke = selected.compositeLocalLinear(1.2f, 0.92f, 0.8f,
                0f, 0f, 0f, 0.5f, 1f, 1f, 1f);
        assertArrayEquals(new float[] {0.6f, 0.46f, 0.4f}, smoke, 1e-6f);
    }

    @Test
    void defaultsToOffAndParsesResourceJsonSafely() {
        String plainJson = """
                {
                  "format_version": 1,
                  "materials": {
                    "mat_a": { "blend": "additive" }
                  },
                  "emitters": [
                    { "name": "e0", "renderer": "sprite", "material": "mat_a", "rate": 1, "lifetime": 1 }
                  ]
                }
                """;
        var plain = EffectJson.read(JsonParser.parseString(plainJson).getAsJsonObject());
        assertEquals(HighlightMapping.OFF, plain.renderSettings().highlightMapping());
        assertEquals(HighlightMapping.OFF, plain.materials().get("mat_a").renderSettings().highlightMapping());
        assertFalse(plain.renderSettings().hdr());
        assertTrue(VfxEngine.resolveParticleViews(Map.of(Identifier.parse("test:plain"), plain)).particleViews().isEmpty());

        String optInJson = """
                {
                  "format_version": 1,
                  "render": {
                    "highlight_mapping": "superwhite"
                  },
                  "materials": {
                    "inherited_with_own_render": {
                      "blend": "additive",
                      "render": { "hdr": true }
                    },
                    "override_custom": {
                      "blend": "alpha",
                      "render": {
                        "highlight_mapping": {
                          "mode": "superwhite",
                          "softness": 6.0,
                          "max_desat": 0.75
                        }
                      }
                    },
                    "override_off": {
                      "blend": "additive",
                      "render": {
                        "hdr": true,
                        "highlight_mapping": "off"
                      }
                    }
                  },
                  "emitters": [
                    { "name": "e0", "renderer": "sprite", "material": "inherited_with_own_render", "rate": 1, "lifetime": 1 }
                  ]
                }
                """;
        var optIn = EffectJson.read(JsonParser.parseString(optInJson).getAsJsonObject());
        assertTrue(optIn.renderSettings().hdr(), "highlight_mapping opt-in must automatically enable linear HDR capture");
        assertEquals(HighlightMapping.SUPERWHITE, optIn.renderSettings().highlightMapping());

        var inherited = optIn.materials().get("inherited_with_own_render").renderSettings();
        assertTrue(inherited.hdr());
        assertEquals(HighlightMapping.SUPERWHITE, inherited.highlightMapping());

        var custom = optIn.materials().get("override_custom").renderSettings();
        assertTrue(custom.hdr());
        assertEquals(new HighlightMapping(HighlightMapping.Mode.SUPERWHITE_HUE, 6.0f, 0.75f), custom.highlightMapping());

        var off = optIn.materials().get("override_off").renderSettings();
        assertTrue(off.hdr());
        assertEquals(HighlightMapping.OFF, off.highlightMapping());

        var plan = VfxEngine.resolveParticleViews(Map.of(Identifier.parse("test:optin"), optIn));
        assertTrue(plan.particleViews().containsKey(optIn));

        assertThrows(JsonParseException.class, () -> EffectJson.read(JsonParser.parseString("""
                {
                  "schema_version": 2,
                  "render": { "highlight_mapping": "unknown_mode" },
                  "materials": {},
                  "emitters": []
                }
                """).getAsJsonObject()));

        assertThrows(JsonParseException.class, () -> EffectJson.read(JsonParser.parseString("""
                {
                  "schema_version": 2,
                  "render": { "highlight_mapping": { "mode": "superwhite", "softness": "bad" } },
                  "materials": {},
                  "emitters": []
                }
                """).getAsJsonObject()));

        assertThrows(IllegalArgumentException.class, () -> new RenderSettings(
                false, RenderSettings.STANDARD.fog(), RenderSettings.STANDARD.meshLod(),
                RenderSettings.STANDARD.indirectLighting(), RenderSettings.BlendColorSpace.LINEAR,
                HighlightMapping.SUPERWHITE));
    }

    @Test
    void leavesUntouchedSceneAndOtherModsBitForBitIdentical() {
        var mapping = HighlightMapping.SUPERWHITE;

        // Untouched vanilla SDR pixel.
        float[] sdr = mapping.compositeLocalLinear(0.78f, 0.72f, 0.56f, 0f, 0f, 0f, 1.0f, 1f, 1f, 1f);
        assertArrayEquals(new float[] { 0.78f, 0.72f, 0.56f }, sdr, 0.0f);

        // Untouched super-white pixel from another non-opt-in mod remains completely unmapped (> 1.0).
        float[] otherModHdr = mapping.compositeLocalLinear(4.5f, 1.2f, 0.3f, 0f, 0f, 0f, 1.0f, 1f, 1f, 1f);
        assertArrayEquals(new float[] { 4.5f, 1.2f, 0.3f }, otherModHdr, 0.0f);

        // Touched pixel whose post-composition sum stays <= 1.0 keeps exact linear result without exposure shift.
        float[] subUnit = mapping.compositeLocalLinear(0.30f, 0.25f, 0.20f, 0.10f, 0.20f, 0.40f, 0.8f, 1f, 1f, 1f);
        assertArrayEquals(new float[] { 0.34f, 0.40f, 0.56f }, subUnit, 1e-6f);
    }

    @Test
    void preservesHueUnderMultiLayerAdditiveAccumulationAndBrightBackground() {
        var mapping = HighlightMapping.SUPERWHITE;

        // Five overlapping ice layers each individually below 1.0 (0.12, 0.36, 0.50) accumulate linearly to (0.60, 1.80, 2.50),
        // then compose onto bright sandstone background (0.78, 0.72, 0.56) -> post-blend (1.38, 2.52, 3.06).
        float layerR = 5 * 0.12f;
        float layerG = 5 * 0.36f;
        float layerB = 5 * 0.50f;
        float[] result = mapping.compositeLocalLinear(0.78f, 0.72f, 0.56f, layerR, layerG, layerB, 1.0f, 1f, 1f, 1f);
        assertTrue(result[0] >= 0.0f && result[0] <= 1.0f);
        assertTrue(result[1] >= 0.0f && result[1] <= 1.0f);
        assertTrue(result[2] >= 0.0f && result[2] <= 1.0f);
        // Dominant ice-blue channel stays highest and does not clip to uniform white (1,1,1).
        assertTrue(result[2] > result[1] && result[1] > result[0],
                "Multi-layer additive ice stack over bright sand must keep B > G > R hue order");
        assertTrue(result[0] < 0.90f, "Red channel must not clip to pure white");

        // Modulate + additive in the same opted-in group applies modulation to background before mapping.
        float[] modulated = mapping.compositeLocalLinear(0.78f, 0.72f, 0.56f, layerR, layerG, layerB, 1.0f, 0.4f, 0.5f, 0.6f);
        assertTrue(modulated[2] > modulated[1] && modulated[1] > modulated[0]);
        assertTrue(modulated[0] < result[0], "Modulation darkens background red channel before highlight mapping");

        // No double-mapping when global NativeHighlightMapping is also enabled (output is already <= 1.0).
        var globalSettings = new NativeHighlightMapping.Settings(
                NativeHighlightMapping.Mode.SUPERWHITE_HUE, HighlightMapping.DEFAULT_SOFTNESS, HighlightMapping.DEFAULT_MAX_DESAT);
        float[] afterGlobal = NativeHighlightMapping.mapLinear(result[0], result[1], result[2], globalSettings);
        assertArrayEquals(result, afterGlobal, 1e-6f);
    }

    @Test
    void transitionsContinuouslyAgainstNonOptInHdrBackgroundAndRespectsExternalOwner() {
        var mapping = HighlightMapping.SUPERWHITE;

        // Smooth C0 transition when a faint opt-in layer overlaps another non-opt-in super-white pixel (3.0, 0.6, 0.2).
        float[] faint = mapping.compositeLocalLinear(3.0f, 0.6f, 0.2f, 0.0005f, 0.001f, 0.002f, 1.0f, 1f, 1f, 1f);
        assertTrue(Math.abs(faint[0] - 3.0f) < 0.01f, "Faint opt-in feather must not cause hard step on another mod's HDR pixel");

        // Native pass eligibility gate yields to shaderpacks, linear pass-through, and float HDR targets.
        assertTrue(NativeHighlightMapping.canApplyToNativePass(true, 1, false));
        assertTrue(NativeHighlightMapping.canApplyToNativePass(true, 2, false));
        assertFalse(NativeHighlightMapping.canApplyToNativePass(false, 1, false));
        assertFalse(NativeHighlightMapping.canApplyToNativePass(true, 0, false));
        assertFalse(NativeHighlightMapping.canApplyToNativePass(true, 1, true));
    }

    @Test
    void compositePipelineLayoutsAndShaderSourceMatchVulkanAndOpenGlContracts() throws IOException {
        var custom = new HighlightMapping(HighlightMapping.Mode.SUPERWHITE_HUE, 5.0f, 0.85f);
        var plain = WorldHdrCapture.createLocalHighlightCompositeForTest(LumenGpuFormat.RGBA16_FLOAT, false, custom);
        var modulated = WorldHdrCapture.createLocalHighlightCompositeForTest(LumenGpuFormat.RGBA16_FLOAT, true, custom);

        assertEquals("0", plain.getShaderDefines().values().get("LFX_LOCAL_HL_HAS_MODULATION"));
        assertEquals("1", modulated.getShaderDefines().values().get("LFX_LOCAL_HL_HAS_MODULATION"));
        assertEquals("1", plain.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAP"));
        assertEquals("5.0", plain.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_SOFTNESS"));
        assertEquals("0.85", plain.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAX_DESAT"));
        assertNotEquals(plain.getLocation(), modulated.getLocation());

        // Descriptor layout samplers must exactly match shader declarations for Vulkan and OpenGL.
        assertEquals(java.util.List.of("SceneSampler", "TranslucencySampler"),
                plain.getBindGroupLayouts().getFirst().getSamplers());
        assertEquals(java.util.List.of("SceneSampler", "TranslucencySampler", "ModulationSampler"),
                modulated.getBindGroupLayouts().getFirst().getSamplers());

        try (var in = LocalHighlightMappingTest.class.getClassLoader()
                .getResourceAsStream("assets/lumenfx/shaders/post/local_highlight_composite.fsh")) {
            assertNotNull(in, "Missing assets/lumenfx/shaders/post/local_highlight_composite.fsh");
            String source = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(source.contains("#moj_import <lumenfx:native_highlight_map.glsl>"));
            assertTrue(source.contains("LFX_LOCAL_HL_HAS_MODULATION"));
            assertTrue(source.contains("lfxMapNativeHighlights(composed)"));
        }
    }

    @Test
    void particleLightOptInDefaultsOffAndPreservesHueOnBrightGround() {
        var plainLight = new ParticleLight(1L, 0, Vec3.ZERO, 1100f, new Vec3(115.6, 29.3, 162.0),
                5f, 1f, true, false, false, 0.05f, 0f, 1f);
        assertEquals(HighlightMapping.OFF, plainLight.highlightMapping());
        assertSame(plainLight, plainLight.withHighlightMapping(HighlightMapping.OFF));

        var optedIn = plainLight.withHighlightMapping(HighlightMapping.SUPERWHITE);
        assertEquals(HighlightMapping.SUPERWHITE, optedIn.highlightMapping());
        assertEquals(1100f, optedIn.radius());
        assertEquals(5f, optedIn.exponent());
        assertEquals(1f, optedIn.inverseExposureBlend());

        var nullSafe = new ParticleLight(1L, 0, Vec3.ZERO, 500f, Vec3.ZERO,
                1f, 0f, true, false, false, 0f, 0f, 1f, null);
        assertEquals(HighlightMapping.OFF, nullSafe.highlightMapping());

        // Light-only effect opting into render.highlight_mapping automatically enables linear HDR capture.
        String lightOnlyOptIn = """
                {
                  "format_version": 1,
                  "render": { "highlight_mapping": "superwhite" },
                  "materials": {},
                  "emitters": [
                    {
                      "name": "emitter_light",
                      "renderer": "light",
                      "integrator": "niagara",
                      "material": "",
                      "light": {},
                      "rate": 1,
                      "lifetime": 5
                    }
                  ]
                }
                """;
        var parsed = EffectJson.read(JsonParser.parseString(lightOnlyOptIn).getAsJsonObject());
        assertTrue(parsed.renderSettings().hdr());
        assertEquals(HighlightMapping.SUPERWHITE, parsed.renderSettings().highlightMapping());
        assertTrue(VfxEngine.resolveParticleViews(Map.of(Identifier.parse("test:light_optin"), parsed))
                .particleViews().containsKey(parsed));

        // Emulate non-inverse-squared purple-magenta particle light (radius=1100cm, height=500cm, exponent=5)
        // over bright sand (0.67, 0.61, 0.42): additive delta ~(7.74, 1.79, 6.82) -> unmapped (8.41, 2.40, 7.24)
        // would clip all three channels to (1, 1, 1) pure white on native UNORM.
        var mapping = HighlightMapping.SUPERWHITE;
        float[] mapped = mapping.compositeLocalLinear(0.67f, 0.61f, 0.42f, 7.74f, 1.79f, 6.82f, 1.0f, 1f, 1f, 1f);
        assertTrue(mapped[0] >= 0f && mapped[0] <= 1f);
        assertTrue(mapped[1] >= 0f && mapped[1] <= 1f);
        assertTrue(mapped[2] >= 0f && mapped[2] <= 1f);
        assertTrue(mapped[0] > mapped[2] && mapped[2] > mapped[1],
                "Mapped ground light must preserve R > B > G purple-magenta order instead of clipping to white");
        assertTrue(mapped[1] < 0.85f, "Green channel must stay clearly below pure white");

        // Pixels outside the light radius (layerRgb = 0, layerA = 1) remain bit-for-bit identical.
        float[] outside = mapping.compositeLocalLinear(0.67f, 0.61f, 0.42f, 0f, 0f, 0f, 1.0f, 1f, 1f, 1f);
        assertArrayEquals(new float[] { 0.67f, 0.61f, 0.42f }, outside, 0.0f);

        // Dim outer falloff pixels where scene + light <= 1.0 keep exact linear additive brightness without darkening.
        float[] outerFalloff = mapping.compositeLocalLinear(0.30f, 0.25f, 0.20f, 0.25f, 0.06f, 0.22f, 1.0f, 1f, 1f, 1f);
        assertArrayEquals(new float[] { 0.55f, 0.31f, 0.42f }, outerFalloff, 1e-6f);
    }
}
