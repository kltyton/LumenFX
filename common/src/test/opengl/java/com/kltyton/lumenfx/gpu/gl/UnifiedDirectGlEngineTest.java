package com.kltyton.lumenfx.gpu.gl;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend;
import com.kltyton.lumenfx.compat.LumenMath;
import com.kltyton.lumenfx.compat.LumenOffHeapCopy;
import com.kltyton.lumenfx.gpu.buffer.LumenStd140Builder;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenVertexFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.math.HalfFloat;
import java.io.IOException;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.stream.Stream;
import org.joml.Matrix4f;
import org.junit.jupiter.api.Test;

/**
 * Unified engine verification suite for all OpenGL-direct targets (26.1.2, 1.21.1, 1.20.1; Java 17/21/25).
 * Intentionally avoids importing Minecraft Identifier/ResourceLocation directly so it compiles identically
 * across both Identifier (26.1.2) and ResourceLocation (1.21.1/1.20.1) targets.
 */
class UnifiedDirectGlEngineTest {

    @Test
    void halfFloatMatchesIeee754Binary16Semantics() {
        assertEquals(0.0f, HalfFloat.toFloat(HalfFloat.fromFloat(0.0f)));
        assertEquals(Float.floatToRawIntBits(-0.0f), Float.floatToRawIntBits(HalfFloat.toFloat(HalfFloat.fromFloat(-0.0f))));
        assertEquals(1.0f, HalfFloat.toFloat(HalfFloat.fromFloat(1.0f)));
        assertEquals(-2.5f, HalfFloat.toFloat(HalfFloat.fromFloat(-2.5f)));
        assertEquals(65504.0f, HalfFloat.toFloat(HalfFloat.fromFloat(65504.0f)));
        assertTrue(Float.isInfinite(HalfFloat.toFloat(HalfFloat.fromFloat(100000.0f))));
        assertTrue(Float.isNaN(HalfFloat.toFloat(HalfFloat.fromFloat(Float.NaN))));

        // Subnormal round-trip (smallest positive binary16 subnormal = 2^-24)
        float minSubnormal = Math.scalb(1.0f, -24);
        short encodedSub = HalfFloat.fromFloat(minSubnormal);
        assertEquals(1, encodedSub & 0xFFFF);
        assertEquals(minSubnormal, HalfFloat.toFloat(encodedSub));

        float piHalf = HalfFloat.toFloat(HalfFloat.fromFloat(3.1415927f));
        assertEquals(3.140625f, piHalf, 1e-6f);
    }

    @Test
    void lumenMathClampAndCeilDivMatchJdkSemantics() {
        assertEquals(5, LumenMath.clamp(5, 0, 10));
        assertEquals(0, LumenMath.clamp(-3, 0, 10));
        assertEquals(10, LumenMath.clamp(42, 0, 10));
        assertEquals(10, LumenMath.clamp(42L, 0, 10));
        assertEquals(1.5f, LumenMath.clamp(1.5f, 0.0f, 2.0f));
        assertEquals(2.0, LumenMath.clamp(3.0, 0.0, 2.0));
        assertThrows(IllegalArgumentException.class, () -> LumenMath.clamp(1, 5, 2));
        assertThrows(IllegalArgumentException.class, () -> LumenMath.clamp(1.0f, Float.NaN, 2.0f));

        assertEquals(3, LumenMath.ceilDiv(7, 3));
        assertEquals(3, LumenMath.ceilDiv(9, 3));
        assertEquals(-2, LumenMath.ceilDiv(-7, 3));
        assertEquals(3L, LumenMath.ceilDiv(7L, 3));
    }

    @Test
    void offHeapFloatCopyWritesExactSubrangeAndChecksBounds() {
        ByteBuffer direct = ByteBuffer.allocateDirect(8 * Float.BYTES).order(ByteOrder.nativeOrder());
        for (int i = 0; i < 8; i++) {
            direct.putFloat(i * Float.BYTES, -1.0f);
        }
        float[] src = {10.5f, 20.25f, 30.75f, 40.125f, 50.0f};
        LumenOffHeapCopy.Target target = LumenOffHeapCopy.ofBuffer(direct);
        target.copyFloats(src, 1, 2L * Float.BYTES, 3);

        assertEquals(-1.0f, direct.getFloat(0));
        assertEquals(-1.0f, direct.getFloat(Float.BYTES));
        assertEquals(20.25f, direct.getFloat(2 * Float.BYTES));
        assertEquals(30.75f, direct.getFloat(3 * Float.BYTES));
        assertEquals(40.125f, direct.getFloat(4 * Float.BYTES));
        assertEquals(-1.0f, direct.getFloat(5 * Float.BYTES));

        assertThrows(IndexOutOfBoundsException.class, () -> target.copyFloats(src, 0, 6L * Float.BYTES, 3));
        assertThrows(IllegalArgumentException.class, () -> LumenOffHeapCopy.ofBuffer(ByteBuffer.allocate(16)));
    }

    @Test
    void shaderPreprocessorExpandsBuiltinIncludesDefinesAndDeduplicatesCycles() {
        String source = """
                #version 330 core
                #moj_import <minecraft:projection.glsl>
                #moj_import <minecraft:dynamictransforms.glsl>
                #moj_import <minecraft:globals.glsl>
                #moj_import <minecraft:fog.glsl>
                #moj_import <minecraft:sample_lightmap.glsl>
                #moj_import <lumenfx:custom_a.glsl>
                void main() { gl_Position = ProjMat * ModelViewMat * vec4(0.0, 0.0, 0.0, 1.0); }
                """;
        LumenShaderDefines defines = LumenShaderDefines.builder()
                .define("LUMEN_TEST_FLAG")
                .define("LUMEN_QUALITY", 2)
                .build();

        var shaderId = LumenFx.id("shaders/core/test_shader.vsh");
        String processed = DirectGlShaderPreprocessor.preprocess(source, shaderId, defines, key -> {
            String s = key.toString();
            if (s.endsWith("custom_a.glsl")) {
                return "#moj_import <lumenfx:custom_b.glsl>\nfloat helperA() { return helperB(); }\n";
            }
            if (s.endsWith("custom_b.glsl")) {
                // Deliberate cyclic reference back to custom_a.glsl must be deduplicated cleanly
                return "#moj_import <lumenfx:custom_a.glsl>\nfloat helperB() { return 1.0; }\n";
            }
            return null;
        });

        assertTrue(processed.contains("#version 330 core\n#define LUMEN_QUALITY 2\n#define LUMEN_TEST_FLAG\n"));
        assertTrue(processed.contains("uniform Projection"));
        assertTrue(processed.contains("uniform DynamicTransforms"));
        assertTrue(processed.contains("uniform Globals"));
        assertTrue(processed.contains("uniform Fog"));
        assertTrue(processed.contains("sample_lightmap("));
        assertTrue(processed.contains("float helperA()"));
        assertTrue(processed.contains("float helperB()"));
        assertFalse(processed.contains("#moj_import"));

        assertThrows(IllegalStateException.class, () -> DirectGlShaderPreprocessor.preprocess(
                "#version 330 core\n#moj_import <lumenfx:does_not_exist.glsl>\nvoid main() {}\n",
                shaderId, LumenShaderDefines.EMPTY, key -> null));
    }

    @Test
    void allUnifiedCoreAndPostShadersPreprocessWithoutUnresolvedImports() throws IOException {
        Path shadersRoot = Path.of("common/src/main/resources/assets/lumenfx/shaders");
        assertTrue(Files.isDirectory(shadersRoot), "Expected shaders directory at " + shadersRoot.toAbsolutePath());

        List<Path> shaderFiles = new ArrayList<>();
        for (String subdir : new String[]{"core", "post"}) {
            Path dir = shadersRoot.resolve(subdir);
            if (Files.isDirectory(dir)) {
                try (Stream<Path> walk = Files.walk(dir)) {
                    walk.filter(Files::isRegularFile)
                            .filter(p -> {
                                String n = p.getFileName().toString();
                                return n.endsWith(".vsh") || n.endsWith(".fsh");
                            })
                            .forEach(shaderFiles::add);
                }
            }
        }
        assertFalse(shaderFiles.isEmpty(), "Expected unified core/post shaders to exist");

        ClassLoader cl = UnifiedDirectGlEngineTest.class.getClassLoader();
        for (Path shaderPath : shaderFiles) {
            String rel = shadersRoot.relativize(shaderPath).toString().replace('\\', '/');
            String raw = Files.readString(shaderPath, StandardCharsets.UTF_8);
            var id = LumenFx.id("shaders/" + rel);
            String expanded = DirectGlShaderPreprocessor.preprocess(raw, id, LumenShaderDefines.EMPTY, key -> {
                String k = key.toString();
                int colon = k.indexOf(':');
                String ns = colon >= 0 ? k.substring(0, colon) : "minecraft";
                String p = colon >= 0 ? k.substring(colon + 1) : k;
                Path disk = Path.of("common/src/main/resources/assets", ns, p);
                if (Files.isRegularFile(disk)) {
                    try {
                        return Files.readString(disk, StandardCharsets.UTF_8);
                    } catch (IOException e) {
                        throw new RuntimeException(e);
                    }
                }
                try (InputStream in = cl.getResourceAsStream("assets/" + ns + "/" + p)) {
                    if (in != null) {
                        return new String(in.readAllBytes(), StandardCharsets.UTF_8);
                    }
                } catch (IOException e) {
                    throw new RuntimeException(e);
                }
                return null;
            });
            assertFalse(expanded.contains("#moj_import"), "Unresolved #moj_import remained in " + rel);
        }
    }

    @Test
    void pipelineBuilderAndToBuilderPreserveMrtDualSourceAndVertexBindings() {
        LumenVertexFormat vfmt = LumenVertexFormat.builder(0)
                .addAttribute("Position", LumenGpuFormat.RGB32_FLOAT)
                .addAttribute("UV0", LumenGpuFormat.RG32_FLOAT)
                .build();
        assertEquals(20, vfmt.getVertexSize());

        LumenColorTargetState dualSourceTarget = new LumenColorTargetState(
                Optional.of(ParticleDualSourceBlend.SCENE), LumenGpuFormat.RGBA16_FLOAT, LumenColorTargetState.WRITE_ALL);
        LumenColorTargetState velocityTarget = new LumenColorTargetState(
                Optional.empty(), LumenGpuFormat.RG16_FLOAT, LumenColorTargetState.WRITE_RED | LumenColorTargetState.WRITE_GREEN);
        LumenDepthStencilState depthState = new LumenDepthStencilState(LumenCompareOp.LESS_THAN_OR_EQUAL, false);

        LumenRenderPipeline base = LumenRenderPipeline.builder(LumenRenderPipeline.MATRICES_PROJECTION_SNIPPET)
                .withLocation(LumenFx.id("pipeline/test_mrt"))
                .withVertexShader(LumenFx.id("core/instance_sprite"))
                .withFragmentShader(LumenFx.id("core/effect"))
                .withShaderDefine("TEST_DEF", 1)
                .withVertexBinding(0, vfmt)
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withColorTargetState(0, dualSourceTarget)
                .withColorTargetState(1, velocityTarget)
                .withDepthStencilState(depthState)
                .withCull(false)
                .build();

        LumenRenderPipeline derived = base.toBuilder()
                .withLocation(LumenFx.id("pipeline/test_mrt_derived"))
                .withShaderDefine("DERIVED_FLAG")
                .build();

        assertEquals(2, derived.getColorTargetStates().length);
        assertSame(ParticleDualSourceBlend.SCENE, derived.getColorTargetStates()[0].blendFunction().orElseThrow());
        assertEquals(LumenGpuFormat.RG16_FLOAT, derived.getColorTargetStates()[1].format());
        assertEquals(depthState, derived.getDepthStencilState());
        assertFalse(derived.isCull());
        assertEquals(vfmt, derived.getVertexFormatBinding(0));
        assertEquals("1", derived.getShaderDefines().values().get("TEST_DEF"));
        assertTrue(derived.getShaderDefines().flags().contains("DERIVED_FLAG"));
    }

    @Test
    void std140BuilderPacksAlignedScalarsVectorsAndMatrices() {
        Matrix4f mat = new Matrix4f().identity().m30(7.0f).m33(2.0f);
        ByteBuffer heapPacked = packStd140Sample(ByteBuffer.allocate(128), mat);
        ByteBuffer directPacked = packStd140Sample(ByteBuffer.allocateDirect(128), mat);

        assertEquals(112, heapPacked.remaining());
        assertEquals(112, directPacked.remaining());
        for (int i = 0; i < 112; i++) {
            assertEquals(directPacked.get(i), heapPacked.get(i), "Mismatch at byte " + i);
        }

        assertEquals(1.5f, heapPacked.getFloat(0));
        assertEquals(2.0f, heapPacked.getFloat(8));
        assertEquals(3.0f, heapPacked.getFloat(12));
        assertEquals(4.0f, heapPacked.getFloat(16));
        assertEquals(6.0f, heapPacked.getFloat(24));
        assertEquals(99, heapPacked.getInt(28));
        assertEquals(4.0f, heapPacked.getFloat(44));
        assertEquals(1.0f, heapPacked.getFloat(48));
        assertEquals(7.0f, heapPacked.getFloat(48 + 12 * 4));
        assertEquals(2.0f, heapPacked.getFloat(48 + 15 * 4));
    }

    private static ByteBuffer packStd140Sample(ByteBuffer storage, Matrix4f mat) {
        return LumenStd140Builder.intoBuffer(storage.order(ByteOrder.LITTLE_ENDIAN))
                .putFloat(1.5f)        // offset 0..4
                .putVec2(2.0f, 3.0f)   // aligned to 8..16
                .putVec3(4.0f, 5.0f, 6.0f) // aligned to 16..28
                .putInt(99)            // offset 28..32 (fits in vec3 tail!)
                .putVec4(1.0f, 2.0f, 3.0f, 4.0f) // aligned to 32..48
                .putMat4f(mat)         // aligned to 48..112
                .get();
    }

    @Test
    void irisBridgeDegradesSafelyWithoutIrisInstalled() {
        assertFalse(IrisBridge.initialize());
        assertFalse(IrisBridge.isActive());
        assertFalse(IrisBridge.isShaderPackInUse());
        assertFalse(IrisBridge.isRenderingShadowPass());
    }
}
