package com.kltyton.lumenfx.client.graphics;

import com.kltyton.lumenfx.client.graphics.shader.RenderPearlShaderStages;
import com.kltyton.lumenfx.client.graphics.shader.RenderPearlSurfaceSource;
import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceShaderAdapter;
import com.kltyton.lumenfx.client.render.texture.layer.TextureLayerView;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import com.mojang.renderpearl.api.pipeline.ShaderSource;
import com.mojang.renderpearl.api.pipeline.ShaderType;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import java.lang.reflect.Proxy;
import java.util.Map;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RenderPearlResourceTest {
    @Test
    void inactiveLightingOutputsDoNotMoveParticleColorOffItsFramebufferAttachment() {
        var id = Identifier.parse("test:material/translucency_volume");
        String shared = """
                #if LFX_VERTEX_STAGE
                #if LFX_TLV_VERTEX
                out vec3 lighting[6];
                #endif
                #else
                #if LFX_TLV_VERTEX
                in vec3 lighting[6];
                #endif
                #endif
                """;
        String vertex = "#version 460 core\n#define LFX_VERTEX_STAGE 1\n" + shared + """
                #if LFX_UNUSED
                layout(location = 0) in vec3 alternate;
                layout(location = 7) out vec3 normal;
                #else
                in vec3 position;
                out vec3 normal;
                #endif
                void main() {}
                """;
        String fragment = "#version 460 core\n" + shared + """
                #if LFX_UNUSED
                layout(location = 0) out vec4 fragColor;
                layout(location = 2) in vec3 normal;
                #else
                in vec3 normal;
                #if LFX_COVERAGE
                layout(location = 1) out float coverage;
                #endif
                out vec4 fragColor;
                out vec4 extra;
                #endif
                void main() {}
                """;
        LumenShaderSource source = (key, type) -> type == ShaderType.VERTEX ? vertex : fragment;
        for (int enabled : new int[]{0, 1, 0}) {
            var pipeline = RenderPipeline.builder().withLocation(id).withVertexShader(id).withFragmentShader(id)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withShaderDefine("LFX_TLV_VERTEX", enabled)
                    .withShaderDefine("LFX_COVERAGE", enabled).build();
            var result = RenderPearlShaderStages.adapt(pipeline, source);
            var vs = result.getShader(id, ShaderType.VERTEX);
            var fs = result.getShader(id, ShaderType.FRAGMENT);
            assertTrue(vs.contains("layout(location = 0) in vec3 position;"));
            int normal = enabled * 6;
            assertTrue(vs.contains("layout(location = " + normal + ") out vec3 normal;"));
            assertTrue(fs.contains("layout(location = " + normal + ") in vec3 normal;"));
            assertEquals(2, fs.lines().filter(line -> line.equals("layout(location = 0) out vec4 fragColor;")).count());
            assertTrue(fs.contains("layout(location = " + (1 + enabled) + ") out vec4 extra;"));
        }
    }

    @Test
    void conditionalMaterialVaryingsUseTheSelectedVariantInBothStagesAndInTheCache() {
        var id = Identifier.parse("test:material/vertex_layout");
        String vertex = """
                #version 460 core
                layout(location = 0) out vec4 fixedValue;
                #if LFX_MOTION
                out vec4 motionHistory[40];
                #endif
                #if (LFX_SG_UV4_MASK & 4) != 0
                out vec4 materialUv;
                #endif
                flat out float basisSign;
                void main() {}
                """;
        String fragment = vertex.replace("out ", "in ");
        LumenShaderSource source = (key, type) -> type == ShaderType.VERTEX ? vertex : fragment;
        for (int mask : new int[]{0, 4, 0}) {
            var pipeline = RenderPipeline.builder().withLocation(id).withVertexShader(id).withFragmentShader(id)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withShaderDefine("LFX_SG_UV4_MASK", mask).build();
            var result = RenderPearlShaderStages.adapt(pipeline, source);
            for (var stage : new ShaderType[]{ShaderType.VERTEX, ShaderType.FRAGMENT}) {
                String linked = result.getShader(id, stage);
                String direction = stage == ShaderType.VERTEX ? "out" : "in";
                int sign = mask == 0 ? 1 : 2;
                assertTrue(linked.contains("layout(location = " + sign + ") flat " + direction + " float basisSign;"));
                assertTrue(linked.contains("#if LFX_MOTION"));
                if (mask == 4) assertTrue(linked.contains("layout(location = 1) " + direction + " vec4 materialUv;"));
            }
        }
    }

    @Test
    void derivedScenePipelinesKeepTheHostPushConstantLayout() {
        for (int bytes : new int[]{0, 20, 32, 64}) {
            var id = Identifier.parse("sodium:pipeline/solid_terrain_" + bytes);
            var host = RenderPipeline.builder().withLocation(id).withVertexShader(id).withFragmentShader(id)
                    .withPrimitiveTopology(PrimitiveTopology.TRIANGLES).withPushConstantSize(bytes).build();
            var source = Blaze3dConversions.fromNative(host);
            var variant = source.toBuilder().withLocation("lumenfx:scene/terrain_" + bytes).build();
            assertEquals(bytes, Blaze3dConversions.toNative(variant).pushConstantSize());
        }
    }

    @Test
    void keepsSodiumVertexFadeAndTheIndependentOitAlphaPass() {
        String source = """
                #version 460 core
                #ifndef OIT_ALPHA_ONLY
                layout(location = 0) out vec4 fragColor;
                #endif
                vec4 calculateFinalColor(vec4 color) {
                    #ifdef OIT_ACCUMULATE
                    color = sampleColorForAccumulation(color);
                    vec4 fogColor = vec4(u_FogColor.rgb * color.a, u_FogColor.a);
                    #else
                    vec4 fogColor = u_FogColor;
                    #endif
                    #ifdef OIT_ALPHA_ONLY
                    float factor = 1.0;
                    #else
                    float factor = v_fadeFactor;
                    #endif
                    return _linearFog(color, v_FragDistance, fogColor, u_EnvironmentFog, u_RenderFog, factor);
                }
                void main() {
                    vec4 color = sampleBlock();
                    color *= v_Color;
                    #ifdef OIT_ALPHA_ONLY
                    executeAlphaOnlyPhase(gl_FragCoord.z, color.a);
                    #else
                    fragColor = calculateFinalColor(color);
                    #endif
                }
                """;
        var terrain = Identifier.parse("sodium:blocks/block_layer_opaque");
        var pipeline = LumenRenderPipeline.builder().withLocation(terrain)
                .withVertexShader(terrain).withFragmentShader(terrain).build();
        var adapter = new SceneSurfaceShaderAdapter((id, type) ->
                type == LumenShaderType.VERTEX ? "#version 330\nvoid main() {}" : source);
        var set = adapter.create(pipeline, SceneSurfaceShaderAdapter.Mode.OPAQUE);
        var result = set.source().get(set.fragment(), LumenShaderType.FRAGMENT);
        assertTrue(result.contains("u_EnvironmentFog, u_RenderFog, v_fadeFactor)"));
        assertFalse(result.contains("executeAlphaOnlyPhase"));
        String alpha = RenderPearlSurfaceSource.fragment(source,
                LumenShaderDefines.builder().define("OIT_ALPHA_ONLY").build(), false, false);
        assertTrue(alpha.contains("executeAlphaOnlyPhase"));
        assertFalse(alpha.contains("out vec4 fragColor"));
        assertFalse(alpha.contains("fragColor = calculateFinalColor"));
    }

    @Test
    void acceptsEverySelectedFaceAndRejectsWholeCubeOrMixedAttachments() {
        GpuTexture cube = texture();
        for (int i = 0; i < 6; i++) {
            var face = view(cube, i, false);
            var pass = RenderPassDescriptor.builder(() -> "face").withColorAttachment(face).build();
            assertEquals(1, LumenRenderPassDescriptor.attachmentLayers(cube, pass, 6));
            assertEquals(6, LumenRenderPassDescriptor.attachmentLayers(texture(), pass, 6));
        }
        for (var invalid : new GpuTextureView[]{view(cube, -1, false), view(cube, 6, false), view(cube, 0, true)}) {
            var whole = RenderPassDescriptor.builder(() -> "invalid").withColorAttachment(invalid).build();
            var mixed = RenderPassDescriptor.builder(() -> "mixed").withColorAttachment(view(cube, 2, false))
                    .withDepthAttachment(invalid).build();
            assertEquals(6, LumenRenderPassDescriptor.attachmentLayers(cube, whole, 6));
            assertEquals(6, LumenRenderPassDescriptor.attachmentLayers(cube, mixed, 6));
        }
    }

    @Test
    void expandsCachedIncludesBeforeMaterialHeaderScanAndKeepsConditionalDefines() {
        var owner = Identifier.parse("test:fire/vertex");
        var root = Identifier.parse("test:material/header.glsl");
        var nested = Identifier.parse("test:material/view.glsl");
        try (var header = ShaderSource.CachedIncludeSource.create(root, "#moj_import \"view.glsl\"\n");
             var view = ShaderSource.CachedIncludeSource.create(nested, "uniform mat4 MaterialView;\n")) {
            var sources = Map.of(root, header, nested, view);
            ShaderSource host = new LumenShaderSource() {
                @Override public String get(Identifier id, ShaderType type) { throw new AssertionError(id); }
                @Override public CachedIncludeSource getInclude(Identifier id) { return sources.get(id); }
            };
            String expanded = RenderPearlShaderStages.expandImports("""
                    #version 330
                    #moj_import <test:material/header.glsl>
                    #moj_import <test:material/view.glsl>
                    #if LFX_VERTEX_MATERIAL
                    void main() {}
                    #endif
                    """, owner, host);
            GlslSourceScanner.header(expanded);
            assertFalse(expanded.contains("#moj_import"));
            assertEquals(1, expanded.lines().filter(line -> line.equals("uniform mat4 MaterialView;")).count());
            assertTrue(expanded.contains("#if LFX_VERTEX_MATERIAL"));
        }
    }

    private static GpuTexture texture() {
        return (GpuTexture) Proxy.newProxyInstance(GpuTexture.class.getClassLoader(), new Class<?>[]{GpuTexture.class},
                (proxy, method, args) -> { throw new AssertionError(method); });
    }

    private static GpuTextureView view(GpuTexture texture, int layer, boolean array) {
        return (GpuTextureView) Proxy.newProxyInstance(GpuTextureView.class.getClassLoader(),
                new Class<?>[]{GpuTextureView.class, TextureLayerView.class}, (proxy, method, args) ->
                        switch (method.getName()) {
                            case "texture" -> texture;
                            case "getWidth", "getHeight" -> 16;
                            case "selectedImageLayer" -> layer;
                            case "samplesImageArray" -> array;
                            default -> throw new AssertionError(method);
                        });
    }
}
