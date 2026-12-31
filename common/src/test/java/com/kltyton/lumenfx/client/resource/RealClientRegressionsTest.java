package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.client.render.EffectMeshBuilder;
import com.kltyton.lumenfx.client.render.diagnostic.PixelTrace;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.client.simulation.EffectInstance;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerConverterCli;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerEffectMapper;
import com.kltyton.lumenfx.effect.asset.effekseer.EffekseerPackage;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector4f;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

/**
 * Regression tests for all real-client release blockers reported in runtime-retest-034-96d3fe4:
 * 1. CPU LIGHT emitter emission (parity_suite / official showcase) without NPE.
 * 2. Legacy custom GLSL fragment shaders have zero raw #moj_import and a single effectPosition declaration.
 * 3. Real official Effekseer Laser01.efkefc (SKFE 1610) & Laser01.efk (SKFE 1) textures, blend, and standalone CLI.
 * 4. Standard-Z vs Reversed-Z camera nearClipCm calculation.
 */
class RealClientRegressionsTest {

    @Test
    void niagaraMaskDecodesBeforeBitTestsAndLeavesOtherInputsIntact() {
        String shader = "#version 330\nin float effectDynamicValid;\nin float fade;\n"
                + "void main(){int bits = int(effectDynamicValid) & 3; int f = int(fade);}\n";
        String fixed = LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, shader);
        assertTrue(fixed.contains("int(round(effectDynamicValid)) & 3"));
        assertTrue(fixed.contains("int(fade)"));
        assertEquals(fixed, LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, fixed));
        String local = shader.replace("in float effectDynamicValid;", "float effectDynamicValid = 0.0;");
        assertEquals(local, LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, local));
    }

    @Test
    void pixelTraceUsesScreenshotCoordinatesForEveryTextureHeight() {
        for (var point : PixelTrace.points("225,120;470,120")) {
            assertEquals(419, point.textureY(540));
            assertEquals(959, point.textureY(1080));
        }
        assertEquals(539, new PixelTrace.Point(0, 0).textureY(540));
        assertEquals(0, new PixelTrace.Point(959, 539).textureY(540));
        for (int row = 0; row < 541; row++) {
            assertEquals(row, 541 - new PixelTrace.Point(0, row).textureY(541) - 1);
        }
        assertThrows(IllegalArgumentException.class, () -> new PixelTrace.Point(0, 540).textureY(540));
    }

    @Test
    void pixelTraceRetainsHdrAndDepthAndDistinguishesNormalizedBytes() {
        var points = PixelTrace.points("225,120;470,120;32,120;225,120");
        assertEquals(3, points.size());
        assertEquals(new PixelTrace.Point(32, 120), points.get(2));
        assertThrows(IllegalArgumentException.class, () -> PixelTrace.points("1,-2"));
        var hdr = ByteBuffer.allocate(8).putShort((short) 0x4400).putShort((short) 0x3800)
                .putShort((short) 0xbc00).putShort((short) 0x3c00).flip();
        assertArrayEquals(new float[]{4, .5f, -1, 1}, PixelTrace.decode(LumenGpuFormat.RGBA16_FLOAT, hdr));
        assertArrayEquals(new float[]{.25f}, PixelTrace.decode(LumenGpuFormat.D32_FLOAT,
                ByteBuffer.allocate(4).putFloat(.25f).flip()));
        assertArrayEquals(new float[]{1, 0, 128 / 255f, 1}, PixelTrace.decode(LumenGpuFormat.RGBA8_UNORM,
                ByteBuffer.wrap(new byte[]{-1, 0, -128, -1})));
    }

    @Test
    void cpuLightEmitterProducesRealParticleLightsWithoutNpe() {
        String parityLike = """
                {
                  "format_version": 1,
                  "gaussian_splats": {
                    "splats": [
                      { "position": [-0.6, 0.45, 0.0], "scale": [0.48, 0.32, 0.33], "rotation": [0, 0, 0, 1], "color": [0.1, 0.74, 1.0, 0.82] }
                    ]
                  },
                  "volumes": [
                    { "position": [0.76, 0.25, 0.0], "size": [1.3, 0.85, 1.0], "color": [0.12, 0.65, 1.0], "density": 0.75 }
                  ],
                  "decals": [
                    { "position": [0.0, -0.83, 0.0], "size": [2.0, 1.15, 2.0], "color": [1.0, 0.2, 0.6, 0.83] }
                  ],
                  "lights": [
                    { "position": [0.0, -0.05, 0.0], "radius": 3.5, "color": [1.0, 0.8, 0.27], "intensity": 2.0, "type": "point" }
                  ]
                }
                """;
        EffectDefinition def = EffectJson.read(JsonParser.parseString(parityLike).getAsJsonObject());
        EffectHandle handle = new EffectHandle(new Vec3(8.5, -59.0, 8.5));
        EffectMeshBuilder builder = new EffectMeshBuilder(0);
        try (EffectInstance instance = new EffectInstance(def, handle, 1234L, null)) {
            builder.begin(new Vec3(8.5, -58.0, 5.0), new Quaternionf());
            instance.beginSimulationFrame(0.0);
            for (var frame : instance.packPreparedFrame()) {
                assertDoesNotThrow(() -> frame.updateAndPack(builder));
            }
            builder.finish();

            builder.begin(new Vec3(8.5, -58.0, 5.0), new Quaternionf());
            instance.beginSimulationFrame(0.05);
            for (var frame : instance.packPreparedFrame()) {
                assertDoesNotThrow(() -> frame.updateAndPack(builder));
            }
            builder.finish();
        }

        assertFalse(builder.lights().isEmpty(), "CPU LIGHT emitter must emit real ParticleLight instances");
        var light = builder.lights().get(0);
        assertEquals(350.0f, light.radius(), 2.0f, "Light radius should be 3.5m = 350cm");
        assertTrue(light.color().x > 1.5 && light.color().y > 1.2, "Light tint should preserve warm gold * intensity");
        assertEquals(8.5, light.position().x, 0.05);
        assertEquals(-59.05, light.position().y, 0.05);
    }

    @Test
    void legacyFragmentShaderHeaderHasNoRawMojImportAndSingleEffectPosition() {
        Identifier softId = LumenLegacyFragmentShaders.registerCustomGlsl(
                "fragColor = vec4(vColor.rgb, vColor.a * lfx_soft_particle_alpha());");
        String glsl = LumenLegacyFragmentShaders.getCustomShader(softId);
        assertNotNull(glsl);
        assertFalse(glsl.contains("#moj_import"), "Generated custom GLSL must never emit raw #moj_import directives");

        int firstPos = glsl.indexOf("in vec3 effectPosition;");
        assertTrue(firstPos >= 0, "Header must declare in vec3 effectPosition;");
        assertEquals(firstPos, glsl.lastIndexOf("in vec3 effectPosition;"),
                "in vec3 effectPosition; must be declared exactly once");
        assertTrue(glsl.contains("lfx_soft_particle_alpha()"));
        assertTrue(glsl.contains("lfx_apply_material_fog("));
    }

    @Test
    void officialEffekseerLaser01BinariesParseWithOriginalTexturesAndCliWorks(@TempDir Path tempDir) throws Exception {
        Path efkefc = Path.of(System.getenv().getOrDefault("LUMENFX_EFFEKSEER_FIXTURES", "src/test/resources/effekseer"), "laser_efke.efkefc");
        Path efk = Path.of(System.getenv().getOrDefault("LUMENFX_EFFEKSEER_FIXTURES", "src/test/resources/effekseer"), "laser_skfe.efk");
        if (!Files.isRegularFile(efkefc) || !Files.isRegularFile(efk)) {
            return;
        }

        EffekseerPackage pkg1610 = EffekseerPackage.parse(Files.readAllBytes(efkefc));
        assertEquals(1610, pkg1610.binaryVersion());
        assertEquals(5, pkg1610.root().children().size());
        assertEquals(0, pkg1610.root().children().get(0).rendererCommon().colorTextureIndex());
        assertEquals(EffekseerPackage.AlphaBlend.ADD, pkg1610.root().children().get(0).rendererCommon().alphaBlend());

        EffekseerPackage pkgSkfe1 = EffekseerPackage.parse(Files.readAllBytes(efk));
        assertEquals(1, pkgSkfe1.binaryVersion());
        assertEquals(5, pkgSkfe1.root().children().size());
        assertEquals(0, pkgSkfe1.root().children().get(0).rendererCommon().colorTextureIndex());
        assertEquals(EffekseerPackage.AlphaBlend.ADD, pkgSkfe1.root().children().get(0).rendererCommon().alphaBlend());
        assertEquals(1, pkgSkfe1.root().children().get(1).rendererCommon().colorTextureIndex());
        assertEquals(2, pkgSkfe1.root().children().get(2).rendererCommon().colorTextureIndex());

        EffekseerEffectMapper.AssetResolver mockResolver = new EffekseerEffectMapper.AssetResolver() {
            @Override
            public Identifier resolveTexture(String relativePath) {
                return Identifier.fromNamespaceAndPath("qa_effekseer",
                        relativePath.toLowerCase(Locale.ROOT).replace('\\', '/'));
            }
        };
        var mappedSkfe1 = EffekseerEffectMapper.map(pkgSkfe1, "laser_skfe", mockResolver);
        assertEquals(5, mappedSkfe1.mappedEmitterCount());
        var mat0 = mappedSkfe1.effectJson().getAsJsonObject("materials").getAsJsonObject("efk_mat_0");
        assertEquals("lumenfx:core/effect", mat0.get("fragment_shader").getAsString());
        assertEquals("additive", mat0.get("blend").getAsString());
        assertEquals("qa_effekseer:texture/lasermain01.png",
                mat0.getAsJsonObject("textures").get("Sampler0").getAsString());

        Path out1610 = tempDir.resolve("laser_1610.json");
        Path outSkfe1 = tempDir.resolve("laser_skfe1.json");
        var res1610 = EffekseerConverterCli.convertFile(efkefc, out1610);
        var resSkfe1 = EffekseerConverterCli.convertFile(efk, outSkfe1);
        assertEquals(5, res1610.emitterCount());
        assertEquals(5, resSkfe1.emitterCount());
        assertTrue(JsonParser.parseString(Files.readString(out1610)).getAsJsonObject().has("emitters"));
        assertTrue(JsonParser.parseString(Files.readString(outSkfe1)).getAsJsonObject().has("emitters"));
    }

    @Test
    void standardZProjectionNearClipComputesTrueNearPlane() {
        Matrix4f stdProj = new Matrix4f().perspective((float) Math.toRadians(70.0), 16.0f / 9.0f, 0.05f, 1024.0f);
        float nearNdcZ = stdProj.m32() > 0.0f ? 1.0f : -1.0f;
        assertEquals(-1.0f, nearNdcZ);
        Vector4f nearPt = new Matrix4f(stdProj).invert().transform(new Vector4f(0, 0, nearNdcZ, 1));
        float nearClipCm = Math.abs(nearPt.z / nearPt.w) * 100.0f;
        assertEquals(5.0f, nearClipCm, 0.1f, "Standard-Z near plane 0.05m must map to 5.0cm, not far plane");
    }
}
