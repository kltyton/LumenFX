package com.kltyton.lumenfx.client.render.hdr;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeHighlightMappingTest {

    @AfterEach
    void restoreDefault() {
        NativeHighlightMapping.setForTesting(NativeHighlightMapping.Settings.OFF);
    }

    @Test
    void defaultsToOffAndParsesDiagnosticParametersSafely() {
        assertEquals(NativeHighlightMapping.Settings.OFF, NativeHighlightMapping.parse(null, null, null));
        assertEquals(NativeHighlightMapping.Settings.OFF, NativeHighlightMapping.parse("", "2.0", "0.5"));
        assertEquals(NativeHighlightMapping.Settings.OFF, NativeHighlightMapping.parse("off", "2.0", "0.5"));
        assertEquals(NativeHighlightMapping.Settings.OFF, NativeHighlightMapping.parse("false", null, null));
        assertEquals(NativeHighlightMapping.Settings.OFF, NativeHighlightMapping.parse("unknown_mode", "2.0", "0.5"));

        var enabled = NativeHighlightMapping.parse("superwhite", "6.0", "0.85");
        assertTrue(enabled.enabled());
        assertEquals(NativeHighlightMapping.Mode.SUPERWHITE_HUE, enabled.mode());
        assertEquals(6.0f, enabled.softness(), 1e-6f);
        assertEquals(0.85f, enabled.maxDesaturation(), 1e-6f);

        // Out-of-range and malformed numeric inputs clamp or fall back cleanly.
        var clamped = NativeHighlightMapping.parse("superwhite_hue", "0.001", "2.5");
        assertEquals(NativeHighlightMapping.MIN_SOFTNESS, clamped.softness(), 1e-6f);
        assertEquals(1.0f, clamped.maxDesaturation(), 1e-6f);

        var fallback = NativeHighlightMapping.parse("on", "not-a-float", "NaN");
        assertEquals(NativeHighlightMapping.DEFAULT_SOFTNESS, fallback.softness(), 1e-6f);
        assertEquals(NativeHighlightMapping.DEFAULT_MAX_DESAT, fallback.maxDesaturation(), 1e-6f);
    }

    @Test
    void restrictsApplicationToNativeDisplayUnormPathsAndMatchesPipelineDefines() {
        var enabled = new NativeHighlightMapping.Settings(NativeHighlightMapping.Mode.SUPERWHITE_HUE, 4.0f, 0.90f);

        // Active ONLY for native display encode (mode 1 or 2) into non-float UNORM targets.
        assertEquals(enabled, NativeHighlightMapping.resolveForPass(true, 1, false, enabled));
        assertEquals(enabled, NativeHighlightMapping.resolveForPass(true, 2, false, enabled));

        // Disabled whenever toggle is off, external shaderpack/post owns tonemap, linear pass-through, or float HDR target.
        assertEquals(NativeHighlightMapping.Settings.OFF,
                NativeHighlightMapping.resolveForPass(true, 1, false, NativeHighlightMapping.Settings.OFF));
        assertEquals(NativeHighlightMapping.Settings.OFF,
                NativeHighlightMapping.resolveForPass(false, 1, false, enabled));
        assertEquals(NativeHighlightMapping.Settings.OFF,
                NativeHighlightMapping.resolveForPass(true, 0, false, enabled));
        assertEquals(NativeHighlightMapping.Settings.OFF,
                NativeHighlightMapping.resolveForPass(true, 1, true, enabled));

        // Verify both linear_to_world and post_process_volume pipelines reflect OFF vs SUPERWHITE_HUE defines cleanly.
        var offTransfer = WorldHdrCapture.createEncodePipelineForTest(1, LumenGpuFormat.RGBA8_UNORM, NativeHighlightMapping.Settings.OFF);
        var onTransfer = WorldHdrCapture.createEncodePipelineForTest(1, LumenGpuFormat.RGBA8_UNORM, enabled);
        assertEquals("0", offTransfer.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAP"));
        assertFalse(offTransfer.getShaderDefines().values().containsKey("LFX_NATIVE_HIGHLIGHT_SOFTNESS"));
        assertEquals("1", onTransfer.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAP"));
        assertEquals("4.0", onTransfer.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_SOFTNESS"));
        assertEquals("0.9", onTransfer.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAX_DESAT"));
        assertNotEquals(offTransfer.getLocation(), onTransfer.getLocation());

        var offPost = PostProcessVolumePass.createPipelineForKey(1, LumenGpuFormat.RGBA8_UNORM, NativeHighlightMapping.Settings.OFF);
        var onPost = PostProcessVolumePass.createPipelineForKey(1, LumenGpuFormat.RGBA8_UNORM, enabled);
        assertEquals("0", offPost.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAP"));
        assertEquals("1", onPost.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAP"));
        assertEquals("4.0", onPost.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_SOFTNESS"));
        assertEquals("0.9", onPost.getShaderDefines().values().get("LFX_NATIVE_HIGHLIGHT_MAX_DESAT"));
        assertNotEquals(offPost.getLocation(), onPost.getLocation());
    }

    @Test
    void preservesExactSdrIdentityAndContinuityAtUnitBoundary() {
        var enabled = new NativeHighlightMapping.Settings(NativeHighlightMapping.Mode.SUPERWHITE_HUE, 4.0f, 0.90f);

        // Dense 3D sweep across the entire SDR cube [0, 1]^3: exact 0.0f difference.
        for (int ir = 0; ir <= 10; ir++) {
            float r = ir * 0.1f;
            for (int ig = 0; ig <= 10; ig++) {
                float g = ig * 0.1f;
                for (int ib = 0; ib <= 10; ib++) {
                    float b = ib * 0.1f;
                    float[] mapped = NativeHighlightMapping.mapLinear(r, g, b, enabled);
                    assertEquals(r, mapped[0], 0.0f);
                    assertEquals(g, mapped[1], 0.0f);
                    assertEquals(b, mapped[2], 0.0f);
                }
            }
        }

        // Key real-scene SDR samples (light sand, sky, pure white, dark stone + modulate) remain bit-identical.
        float[][] sdrSamples = {
                { 0.738f, 0.679f, 0.418f },
                { 0.500f, 0.670f, 1.000f },
                { 1.000f, 1.000f, 1.000f },
                { 0.620f, 0.760f, 0.890f }
        };
        for (float[] s : sdrSamples) {
            float[] mapped = NativeHighlightMapping.mapLinear(s[0], s[1], s[2], enabled);
            assertArrayEquals(s, mapped, 0.0f);
        }

        // C0 continuity across peak = 1.0: no dark ring or jump discontinuity.
        float[][] boundaryRays = {
                { 0.418f, 0.640f, 1.000f },
                { 0.893f, 1.000f, 0.725f },
                { 1.000f, 0.250f, 0.050f }
        };
        float eps = 1.0e-5f;
        for (float[] ray : boundaryRays) {
            float[] justAbove = NativeHighlightMapping.mapLinear(
                    ray[0] * (1.0f + eps), ray[1] * (1.0f + eps), ray[2] * (1.0f + eps), enabled);
            for (int c = 0; c < 3; c++) {
                assertEquals(ray[c], justAbove[c], 1.0e-4f);
            }
        }
    }

    @Test
    void preservesHueAndMonotonicLuminanceGradationForSuperWhitePixels() {
        var enabled = new NativeHighlightMapping.Settings(NativeHighlightMapping.Mode.SUPERWHITE_HUE, 4.0f, 0.90f);
        float[][] rays = {
                { 0.4183f, 0.6404f, 1.0000f }, // cyan-blue ice modulation
                { 0.8930f, 1.0000f, 0.7246f }, // light sand + cool modulation
                { 1.0000f, 0.3500f, 0.1200f }, // warm orange-red slash glow
                { 0.2000f, 1.0000f, 0.4500f }  // emerald-green trail
        };
        float[] peaks = { 1.0f, 1.32f, 2.428f, 5.70f, 12.0f, 23.7f, 100.0f };

        for (float[] ray : rays) {
            float expectedHueRatio = hueRatio(ray[0], ray[1], ray[2]);
            float prevLum = -1.0f;
            for (float peak : peaks) {
                float[] mapped = NativeHighlightMapping.mapLinear(
                        ray[0] * peak, ray[1] * peak, ray[2] * peak, enabled);
                float maxCh = Math.max(mapped[0], Math.max(mapped[1], mapped[2]));
                float minCh = Math.min(mapped[0], Math.min(mapped[1], mapped[2]));
                assertEquals(1.0f, maxCh, 1e-6f);
                assertTrue(minCh >= 0.0f && minCh < 1.0f);
                assertEquals(expectedHueRatio, hueRatio(mapped[0], mapped[1], mapped[2]), 1e-5f);

                float lum = 0.2126f * mapped[0] + 0.7152f * mapped[1] + 0.0722f * mapped[2];
                assertTrue(lum > prevLum, "Luminance must strictly increase with HDR peak");
                prevLum = lum;
            }
        }

        // OFF mode leaves values untouched (exact identity).
        float[] offOut = NativeHighlightMapping.mapLinear(1.0156f, 1.5547f, 2.4277f, NativeHighlightMapping.Settings.OFF);
        assertArrayEquals(new float[] { 1.0156f, 1.5547f, 2.4277f }, offOut, 0.0f);
    }

    @Test
    void shaderSourcesWireSharedIncludeIntoBothNativeEncodePasses() throws IOException {
        String include = readResource("/assets/lumenfx/shaders/include/native_highlight_map.glsl");
        String linearToWorld = readResource("/assets/lumenfx/shaders/post/linear_to_world.fsh");
        String postProcess = readResource("/assets/lumenfx/shaders/post/post_process_volume.fsh");

        assertTrue(include.contains("LFX_NATIVE_HIGHLIGHT_MAP == 1"));
        assertTrue(include.contains("if (peak <= 1.0)"));
        assertTrue(linearToWorld.contains("#moj_import <lumenfx:native_highlight_map.glsl>"));
        assertTrue(linearToWorld.contains("lfxMapNativeHighlights(scene.rgb)"));
        assertTrue(postProcess.contains("#moj_import <lumenfx:native_highlight_map.glsl>"));
        assertTrue(postProcess.contains("lfxMapNativeHighlights(color)"));
    }

    private static float hueRatio(float r, float g, float b) {
        float max = Math.max(r, Math.max(g, b));
        float min = Math.min(r, Math.min(g, b));
        float mid = r + g + b - max - min;
        return (mid - min) / (max - min);
    }

    private static String readResource(String path) throws IOException {
        try (var stream = NativeHighlightMappingTest.class.getResourceAsStream(path)) {
            assertNotNull(stream, "Missing shader resource " + path);
            return new String(stream.readAllBytes(), StandardCharsets.UTF_8);
        }
    }
}
