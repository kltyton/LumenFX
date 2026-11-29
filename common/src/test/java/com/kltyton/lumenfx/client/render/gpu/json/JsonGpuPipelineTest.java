package com.kltyton.lumenfx.client.render.gpu.json;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.EmitterDefinition;
import com.kltyton.lumenfx.effect.MaterialDefinition;
import com.kltyton.lumenfx.effect.noise.VectorFieldVolume;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

final class JsonGpuPipelineTest {
    private static final int SPIRV_MAGIC = 0x07230203;

    private static EffectDefinition parseEffect(String json) {
        return EffectJson.read(
                JsonParser.parseString(json).getAsJsonObject(),
                id -> {
                    float[] data = new float[2 * 2 * 2 * 3];
                    for (int i = 0; i < data.length; i += 3) {
                        data[i] = 1.0f;
                        data[i + 1] = -0.5f;
                        data[i + 2] = 0.25f;
                    }
                    return new VectorFieldVolume(2, 2, 2, -1, -1, -1, 1, 1, 1, data);
                }
        );
    }

    private static void assertValidDualSpirv(ShaderProgram program, String expectedName) {
        assertNotNull(program);
        assertEquals(expectedName, program.name());
        assertTrue(program.capabilities().storageBuffers(), expectedName + " must declare storageBuffers capability");
        ByteBuffer vk = program.vulkanSpirv().order(ByteOrder.LITTLE_ENDIAN);
        ByteBuffer gl = program.openglSpirv().order(ByteOrder.LITTLE_ENDIAN);
        assertTrue(vk.remaining() >= 20, expectedName + " Vulkan SPIR-V must be non-empty");
        assertTrue(gl.remaining() >= 20, expectedName + " OpenGL SPIR-V must be non-empty");
        assertEquals(SPIRV_MAGIC, vk.getInt(0), expectedName + " Vulkan binary must have SPIR-V magic");
        assertEquals(SPIRV_MAGIC, gl.getInt(0), expectedName + " OpenGL binary must have SPIR-V magic");
    }

    @Test
    void allThreeComputeShadersCompileToValidVulkanAndOpenGlSpirv() {
        JsonGpuShaders bundle = JsonGpuShaders.compileAll();
        assertValidDualSpirv(bundle.simStep(), "LumenFXJsonSimStep");
        assertValidDualSpirv(bundle.emitSprites(), "LumenFXJsonEmitSprites");
        assertValidDualSpirv(bundle.emitRibbons(), "LumenFXJsonEmitRibbons");
        assertEquals(7, bundle.simStep().bindings().size());
        assertEquals(9, bundle.emitSprites().bindings().size());
        assertEquals(9, bundle.emitRibbons().bindings().size());
    }

    @Test
    void eligibilityAcceptsStandardSpritesAndRibbonsAndRejectsUnsupportedFeatures() {
        EffectDefinition supported = parseEffect("""
                {
                  "format_version": 1,
                  "render": { "hdr": true },
                  "materials": {
                    "cloud": { "fragment_shader": "lumenfx:core/color", "blend": "alpha" },
                    "glow_ribbon": { "fragment_shader": "lumenfx:core/color", "blend": "additive" },
                    "opaque_mat": { "fragment_shader": "lumenfx:core/color", "blend": "opaque", "depth": { "write": true } },
                    "scene_color_mat": { "fragment_shader": "lumenfx:core/color", "blend": "alpha", "scene_color": true },
                    "scene_depth_mat": { "fragment_shader": "lumenfx:core/color", "blend": "alpha", "scene_depth": true, "depth_projection": true }
                  },
                  "emitters": [
                    {
                      "name": "sprite_ok",
                      "renderer": "sprite",
                      "material": "cloud",
                      "rate": 24,
                      "lifetime": { "min": 0.4, "max": 0.8 },
                      "max_particles": 512,
                      "noise": {
                        "mode": "vector_field",
                        "field": "test:vf",
                        "strength": [0.5, 0.5, 0.5],
                        "frequency": 1.0
                      }
                    },
                    {
                      "name": "ribbon_ok",
                      "renderer": "ribbon",
                      "material": "glow_ribbon",
                      "distance_spacing": 0.1,
                      "lifetime": 0.45,
                      "max_particles": 128,
                      "subdivisions": 4,
                      "width_segments": 2
                    },
                    {
                      "name": "ribbon_too_many",
                      "renderer": "ribbon",
                      "material": "glow_ribbon",
                      "rate": 10,
                      "lifetime": 1.0,
                      "max_particles": 512
                    },
                    {
                      "name": "opaque_rejected",
                      "renderer": "sprite",
                      "material": "opaque_mat",
                      "rate": 10,
                      "lifetime": 1.0
                    },
                    {
                      "name": "scene_color_rejected",
                      "renderer": "sprite",
                      "material": "scene_color_mat",
                      "rate": 10,
                      "lifetime": 1.0
                    },
                    {
                      "name": "scene_depth_rejected",
                      "renderer": "sprite",
                      "material": "scene_depth_mat",
                      "rate": 10,
                      "lifetime": 1.0
                    },
                    {
                      "name": "rate_over_distance_rejected",
                      "renderer": "sprite",
                      "material": "cloud",
                      "rate": 10,
                      "rate_over_distance": 2.0,
                      "lifetime": 1.0
                    }
                  ]
                }
                """);

        assertTrue(JsonGpuEligibility.supportsAnyEmitter(supported));
        for (EmitterDefinition em : supported.emitters()) {
            MaterialDefinition mat = supported.materials().get(em.material());
            boolean expected = em.name().endsWith("_ok");
            assertEquals(expected, JsonGpuEligibility.supportsEmitter(supported, em, mat),
                    "Unexpected eligibility for emitter " + em.name());
        }
    }

    @Test
    void catalogBakesCurvesVectorFieldsAndDeduplicatesDefinitions() {
        EffectDefinition effect = parseEffect("""
                {
                  "format_version": 1,
                  "materials": {
                    "spark": { "fragment_shader": "lumenfx:core/color", "blend": "additive" }
                  },
                  "emitters": [
                    {
                      "name": "vf_emitter",
                      "renderer": "sprite",
                      "material": "spark",
                      "rate": 20,
                      "lifetime": { "min": 0.5, "max": 1.5 },
                      "width": 0.4,
                      "noise": {
                        "mode": "vector_field",
                        "field": "test:vf",
                        "strength": [1.0, 2.0, 3.0],
                        "frequency": 0.5
                      }
                    }
                  ]
                }
                """);

        try (JsonGpuEffectCatalog catalog = new JsonGpuEffectCatalog()) {
            EmitterDefinition em = effect.emitters().getFirst();
            int idx0 = catalog.register(em);
            int idx1 = catalog.register(em);
            assertEquals(0, idx0);
            assertEquals(0, idx1, "Re-registering the same EmitterDefinition must deduplicate");
            assertEquals(1, catalog.defCount());
            assertTrue(catalog.lutVec2Count() >= 27 * JsonGpuEffectCatalog.LUT_SAMPLES);
            // 1 reserved zero entry + 2*2*2 = 9 vec4s
            assertEquals(9, catalog.vfVec4Count());
            // First baked LUT is lifetime [0.5, 1.5]
            float[] lut = catalog.rawLutForTest();
            assertEquals(0.5f, lut[0], 1e-4f);
            assertEquals(1.5f, lut[1], 1e-4f);
        }
    }

    @Test
    void emitterStateSchedulesRateDistanceBurstsTeleportBreakAndCompletion() {
        EffectDefinition effect = parseEffect("""
                {
                  "format_version": 1,
                  "materials": {
                    "trail": { "fragment_shader": "lumenfx:core/color", "blend": "additive" }
                  },
                  "emitters": [
                    {
                      "name": "ribbon_clock",
                      "renderer": "ribbon",
                      "material": "trail",
                      "rate": 8,
                      "distance_spacing": 0.5,
                      "movement_threshold": 5.0,
                      "duration": 1.0,
                      "loop": false,
                      "lifetime": 0.5,
                      "max_particles": 64,
                      "bursts": [
                        { "time": 0.0, "count": 4 }
                      ]
                    }
                  ]
                }
                """);

        EmitterDefinition em = effect.emitters().getFirst();
        JsonGpuEmitterState state = new JsonGpuEmitterState(em, 42L);
        Pose p0 = new EffectHandle(new Vec3(0, 0, 0)).input().pose();
        Pose p1 = new EffectHandle(new Vec3(1.5, 0, 0)).input().pose(); // dist 1.5 -> 3 distance spawns
        Pose pTeleport = new EffectHandle(new Vec3(20.0, 0, 0)).input().pose(); // dist > 5.0 -> breaks ribbonGen

        // Frame 1 (t=10.0 -> initializes start time)
        var s0 = state.stepEmission(10.0, p0, true, false, 1L);
        assertEquals(0, s0.spawnCount());
        assertFalse(state.isFinished(10.0, true));

        // Frame 2 (t=10.25 -> dt=0.25 exact: rate=2 + distance=3 + burst=4 = 9 spawns)
        var s1 = state.stepEmission(10.25, p1, true, false, 2L);
        assertEquals(9, s1.spawnCount());
        assertEquals(0, s1.spawnStartCursor());
        int genBeforeTeleport = s1.ribbonGen();

        // Frame 3 (t=10.5 -> teleport breaks ribbonGen cleanly)
        var s2 = state.stepEmission(10.5, pTeleport, true, false, 3L);
        assertTrue(s2.ribbonGen() > genBeforeTeleport, "Movement exceeding threshold must advance ribbonGen");

        // After duration (1.0s) + lifetime (0.5s) + margin, emitter finishes without GPU readback
        state.stepEmission(11.1, pTeleport, true, false, 4L);
        assertFalse(state.isFinished(11.1, true));
        assertTrue(state.isFinished(12.0, true));
    }
}
