package com.kltyton.lumenfx.client.surface.nativepbr;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.surface.NativePbr;
import com.kltyton.lumenfx.api.client.surface.NativePbr.Mode;
import com.kltyton.lumenfx.api.client.surface.NativePbr.Options;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceSlot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

class NativePbrTest {
    @Test
    void dryCrowdSharesOnlyMatchingMaterialsAcrossCameraReordering() {
        var base = Identifier.parse("test:base");
        var profile = Identifier.parse("test:metal");
        var normal = Identifier.parse("test:normal");
        var pool = new DynamicSurfaceSlot[]{new DynamicSurfaceSlot(0), new DynamicSurfaceSlot(1)};
        var draws = new HashMap<Integer, DynamicSurfaceSlot>();
        var crowd = new NativePbrCrowd<>(pool, draws);
        crowd.beginFrame();
        assertSame(pool[0], crowd.prepare(0, profile, base, null, 0, 1, 1, () -> pool[0]));
        for (int i = 1; i < 144; i++) {
            assertNull(crowd.prepare(i, profile, base, null, 0, 1, 1, () -> { throw new AssertionError(); }));
            assertSame(pool[0], draws.get(i));
        }
        assertSame(pool[1], crowd.prepare(144, profile, base, normal, 0, 1, 1, () -> pool[1]));
        crowd.beginFrame();
        assertSame(pool[0], crowd.prepare(143, profile, base, null, 0, 1, 2, () -> null));
        assertSame(pool[1], crowd.prepare(144, profile, base, normal, 0, 1, 2, () -> null));
        assertNull(crowd.prepare(145, profile, base, normal, 0, 2, 2, () -> null));
        assertFalse(draws.containsKey(145));
    }

    @Test
    void optionsRespectAutoRequestAndForceOff() {
        assertFalse(Options.DEFAULT.enabled(false));
        assertTrue(Options.DEFAULT.enabled(true));
        assertTrue(new Options(Mode.ON, true, true, true).enabled(false));
        assertFalse(new Options(Mode.OFF, true, true, true).enabled(true));
    }

    @Test
    void modRequestsArePerOwnerAndThreadSafe() {
        Identifier a = Identifier.parse("test:mod_a");
        Identifier b = Identifier.parse("test:mod_b");
        try {
            NativePbr.request(a, true);
            NativePbr.request(b, true);
            assertTrue(NativePbr.requested());
            NativePbr.request(a, false);
            assertTrue(NativePbr.requested());
            NativePbr.request(b, false);
            assertFalse(NativePbr.requested());
        } finally {
            NativePbr.request(a, false);
            NativePbr.request(b, false);
        }
    }

    @Test
    void runtimeReloadCyclePreservesUnknownKeysAndHandlesCorruptConfig(@TempDir Path dir) throws Exception {
        NativePbrRuntime.reload(dir, Map.of());
        Path config = dir.resolve("config/lumenfx/native-pbr.json");
        assertTrue(Files.isRegularFile(config));
        assertEquals(Mode.AUTO, NativePbrRuntime.options().mode());

        Files.writeString(config, "{\"mode\":\"auto\",\"customKey\":42,\"blocks\":false}");
        NativePbrRuntime.reload(dir, Map.of());
        assertEquals(Mode.AUTO, NativePbrRuntime.options().mode());
        assertFalse(NativePbrRuntime.options().blocks());

        assertTrue(NativePbrRuntime.cycle());
        assertEquals(Mode.ON, NativePbrRuntime.options().mode());
        var parsed = JsonParser.parseString(Files.readString(config)).getAsJsonObject();
        assertEquals(42, parsed.get("customKey").getAsInt());
        assertFalse(parsed.get("blocks").getAsBoolean());

        assertTrue(NativePbrRuntime.cycle());
        assertEquals(Mode.OFF, NativePbrRuntime.options().mode());
        assertTrue(NativePbrRuntime.cycle());
        assertEquals(Mode.AUTO, NativePbrRuntime.options().mode());

        Files.writeString(config, "{\"mode\":\"invalid_mode\"}");
        NativePbrRuntime.reload(dir, Map.of());
        assertEquals(Mode.OFF, NativePbrRuntime.options().mode());
        assertFalse(NativePbrRuntime.cycle());
    }

    @Test
    void shaderPatchingHandlesTerrainEntityAndLegacy() {
        String terrainVsh = """
                #version 330
                #extension GL_ARB_separate_shader_objects : require
                void main() {
                    gl_Position = ProjMat * ModelViewMat * vec4(pos, 1.0);
                }
                """;
        String patchedVsh = NativePbrShader.vertex(terrainVsh);
        assertTrue(patchedVsh.contains("layout(location=12) out vec3 lfxPbrPosition;"));
        assertTrue(patchedVsh.contains("layout(location=13) out vec4 lfxPbrLight;"));

        String terrainFsh = """
                #version 330
                #extension GL_ARB_separate_shader_objects : require
                uniform sampler2D Sampler0;
                in vec2 texCoord0;
                vec4 sampleNearest(sampler2D s, vec2 uv, vec2 p) { return texture(s, uv); }
                void main() {
                    vec4 color = sampleNearest(Sampler0, texCoord0, vec2(1.0));
                    fragColor = calculateFinalColor(color);
                }
                """;
        String patchedTerrainFsh = NativePbrShader.fragment(terrainFsh, false);
        assertTrue(patchedTerrainFsh.contains("sampleNearest(s, uv, 1.0 / vec2(textureSize(s, 0)))"));
        assertTrue(patchedTerrainFsh.contains("if (dot(face, v) < 0.0) face = -face;"));

        String legacyFsh = """
                #version 150
                uniform sampler2D Sampler0;
                in vec2 texCoord0;
                void main() {
                    vec4 color = texture(Sampler0, texCoord0);
                    fragColor = linear_fog(color, vertexDistance, FogStart, FogEnd, FogColor);
                }
                """;
        String patchedLegacyFsh = NativePbrShader.fragment(legacyFsh, true);
        assertTrue(patchedLegacyFsh.contains("uniform int LfxPbrActive;"));
        assertTrue(patchedLegacyFsh.contains("textureLod(s, uv, 0.0)"));
    }

    @Test
    void sunlightAndBlockLightAreIndependentOfAlbedoAndAmbientBrightness() {
        String position = "void main() { gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0); }";
        String host = NativePbrShader.vertex("uniform sampler2D Sampler2;\nin ivec2 UV2;\n" + position);
        assertTrue(host.contains("vec2(UV2) / 240.0"));
        assertTrue(host.contains("texelFetch(Sampler2, ivec2(0, 15), 0)"));
        assertTrue(host.contains("texelFetch(Sampler2, ivec2(0, 0), 0)"));
        assertTrue(host.contains("lfxSky - lfxAmbient"));
        assertTrue(host.contains("max(lfxBrightness.x, lfxBrightness.y * lfxDay)"));
        assertTrue(host.contains("!defined(EMISSIVE) && !defined(OIT_ALPHA_ONLY)"));
        String sodium = NativePbrShader.vertex("uniform sampler2D u_LightTex;\nvec2 _vert_tex_light_coord;\n" + position);
        assertTrue(sodium.contains("_vert_tex_light_coord * 256.0 - 8.0"));
        assertTrue(sodium.contains("texelFetch(u_LightTex, ivec2(0, 15), 0)"));
        assertFalse(sodium.contains("Sampler2"));
        assertTrue(NativePbrShader.vertex(position).contains("lfxPbrLight.w = 0.0;"));
        String fs = NativePbrShader.fragment("uniform sampler2D Sampler0;\nin vec2 texCoord0;\n"
                + "void main() { fragColor = apply_fog(color, distance); }", false);
        assertTrue(fs.contains("in vec4 lfxPbrLight;"));
        assertFalse(fs.contains("(lit+0.002)/(base+0.01)"));
        assertTrue(fs.contains("(spec/(1.0+spec)) * (direct*ao)"));
        assertTrue(fs.contains("if (!reflective && emission == 0.0) return shaded;"));
        assertTrue(fs.contains("if (!reflective) return mix(shaded,max(base,shaded),emission);"));
    }

    @Test
    void sodiumUsesItsOwnCoordinatesAndMaterialSampler() {
        assertTrue(NativePbrShader.supports("sodium", "blocks/block_layer_opaque"));
        assertFalse(NativePbrShader.supports("unrelated", "core/entity"));
        String vs = "void main() { gl_Position = u_ProjectionMatrix * u_ModelViewMatrix * vec4(position, 1.0); }";
        String fs = "uniform sampler2D u_BlockTex;\nin vec2 v_TexCoord;\n"
                + "void main() { vec4 color = texture(u_BlockTex, v_TexCoord); fragColor = _linearFog(color, d); }";
        assertTrue(NativePbrShader.vertex(vs).contains("mat3(u_ModelViewMatrix)"));
        String patched = NativePbrShader.fragment(fs, false);
        assertTrue(patched.contains("lfxPbr(color.rgb, v_TexCoord)"));
        assertFalse(patched.contains("Sampler0"));
        assertEquals(fs, NativePbrShader.fragment(fs, true));
        String legacy = NativePbrShader.sodiumOpenGlFragment(fs.replace("color", "diffuseColor"));
        assertTrue(legacy.contains("LfxPbrActive != 0"));
        assertTrue(legacy.contains("diffuseColor.rgb = lfxPbr(diffuseColor.rgb, v_TexCoord)"));
    }

    @Test
    void atlasPaddingRespectsAtlasGutter() {
        assertEquals(0, NativePbrAtlas.gutter(0, 0, 96, 96)); // sparse 1.x atlas, unmapped neighbor
        assertEquals(2, NativePbrAtlas.gutter(16, 16, 16, 16));
        assertEquals(1, NativePbrAtlas.gutter(1, 1, 16, 16));
        assertEquals(0, NativePbrAtlas.gutter(16, 16, 0, 16));
    }
}
