package com.kltyton.lumenfx.client.compat.iris.surface;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

final class EntitySurfaceShaderSourceTest {
    @Test
    void dispatchesConditionalSamplerWrappersBySamplerAndPreservesSamplingArguments() {
        String source = """
                #version 150
                layout(binding = 0) uniform highp sampler2D gtexture, normals, specular;
                uniform mediump sampler2D iris_Sampler0, shadowTex;
                #if defined(PROGRAM_GBUFFERS_TERRAIN) && defined(POM)
                #define surface_lookup(sourceImage) textureGrad(sourceImage /* sampler */, parallax_uv, uv_gradient[0], uv_gradient[1])
                #else
                #define surface_lookup(materialMap) texture(materialMap, uv, lod_bias)
                #endif
                #define renamed_pack_read(textureInput) texture(textureInput, normal_uv)
                #define explicit_lod_read(lodSampler, coord, requestedLod) textureLod(lodSampler, coord, requestedLod)
                #define complex_sample(s) mix(texture(s, uv), texture(s, uv2), 0.5)
                vec4 albedo = surface_lookup(gtexture);
                vec3 normalMap = surface_lookup(normals).xyz;
                vec4 specularMap = surface_lookup(specular);
                vec4 shadowMap = surface_lookup(shadowTex);
                vec4 renamed = renamed_pack_read(iris_Sampler0);
                vec4 lodColor = explicit_lod_read(gtexture, lod_uv, requested_lod);
                vec4 complexValue = complex_sample(gtexture);
                vec4 unrelated = texture(shadowTex, uv);
                #undef surface_lookup
                """;

        String patched = EntitySurfaceShaderSource.augmentFragment("entity", source);

        assertTrue(patched.contains("#if defined(PROGRAM_GBUFFERS_TERRAIN) && defined(POM)"));
        assertTrue(patched.contains("#else\n#define surface_lookup(materialMap)"));
        assertTrue(patched.contains("#endif\n#define renamed_pack_read"));
        assertTrue(patched.contains("LFXSURF_SAMPLE_3(sourceImage, textureGrad, parallax_uv, uv_gradient[0], uv_gradient[1])"));
        assertTrue(patched.contains("LFXSURF_SAMPLE_2(materialMap, textureBias, uv, lod_bias)"));
        assertTrue(patched.contains("#define LFXSURF_SAMPLE_gtexture_textureGrad(s, a0, a1, a2) lfxSurf_texGradA(s, a0, a1, a2)"));
        assertTrue(patched.contains("#define LFXSURF_SAMPLE_normals_textureGrad(s, a0, a1, a2) lfxSurf_texGradN(s, a0, a1, a2)"));
        assertTrue(patched.contains("#define LFXSURF_SAMPLE_specular_textureBias(s, a0, a1) lfxSurf_texS(s, a0, a1)"));
        assertTrue(patched.contains("#define LFXSURF_SAMPLE_shadowTex_textureGrad(s, a0, a1, a2) textureGrad(s, a0, a1, a2)"));
        assertTrue(patched.contains("#define LFXSURF_SAMPLE_shadowTex_textureBias(s, a0, a1) texture(s, a0, a1)"));
        assertTrue(patched.contains("LFXSURF_SAMPLE_1(textureInput, texture, normal_uv)"));
        assertTrue(patched.contains("LFXSURF_SAMPLE_2(lodSampler, textureLod, coord, requestedLod)"));
        assertTrue(patched.contains("#define LFXSURF_SAMPLE_gtexture_textureLod(s, a0, a1) lfxSurf_texLodA(s, a0, a1)"));
        assertTrue(patched.contains("#define complex_sample(s) mix(texture(s, uv), texture(s, uv2), 0.5)"));
        assertTrue(patched.contains("vec4 unrelated = texture(shadowTex, uv);"));
        assertTrue(patched.contains("#undef surface_lookup"));
        assertTrue(patched.contains("uniform highp sampler2D gtexture, normals, specular;"));
        assertTrue(patched.contains("uniform mediump sampler2D iris_Sampler0, shadowTex;"));
        assertFalse(patched.contains("textureGrad(sourceImage /* sampler */, parallax_uv, uv_gradient[0], uv_gradient[1])"));
    }

    @Test
    void readsOnlyHeightOnRayStepsAndKeepsTheFullNormalAtTheHit() {
        String source = """
                #version 150
                uniform sampler2D gtexture, normals;
                vec4 lookup(vec2 p) {
                    p = fract(p) * tile.xy + tile.zw;
                    return textureGrad(normals, p, dx, dy);
                }
                vec4 decode(vec2 p) { return texture(normals, p) * 0.5; }
                vec4 full = lookup(uv);
                float height = lookup(fract(uv + stepUV)) /* tap */ .a;
                float shadow = textureLod(normals, a, lod).w;
                vec2 xy = texture(normals, uv).xy;
                vec2 both = lookup(uv).ab;
                float custom = decode(uv).a;
                vec4 albedo = texture(gtexture, uv);
                """;
        String patched = EntitySurfaceShaderSource.augmentFragment("entity", source);
        assertTrue(patched.contains("vec4 full = lookup(uv)"));
        assertTrue(patched.contains("return lfxSurf_texGradN(normals, p, dx, dy)"));
        assertTrue(patched.contains("return lfxSurf_texGradH(normals, p, dx, dy)"));
        assertTrue(patched.contains("lfxSurf_height_lookup(fract(uv + stepUV)) /* tap */ .a"));
        assertTrue(patched.contains("lfxSurf_texLodH(normals, a, lod).w"));
        assertTrue(patched.contains("lfxSurf_texN(normals, uv).xy"));
        assertTrue(patched.contains("vec2 both = lookup(uv).ab"));
        assertTrue(patched.contains("float custom = decode(uv).a"));
        assertFalse(patched.contains("lfxSurf_height_decode"));
        assertEquals(2, patched.lines().map(String::trim).filter("p = fract(p) * tile.xy + tile.zw;"::equals).count());
    }

    @Test
    void leavesNonEntityProgramsAndShadowSamplingUntouched() {
        String source = """
                #version 150
                uniform sampler2D gtexture;
                vec4 color = texture(gtexture, uv);
                """;

        assertEquals(source, EntitySurfaceShaderSource.augmentFragment("shadow", source));
    }
}
