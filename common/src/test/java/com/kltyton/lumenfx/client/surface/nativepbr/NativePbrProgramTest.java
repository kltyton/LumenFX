package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.client.render.scene.surface.SceneSurfaceShaderAdapter;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceException;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import net.minecraft.resources.Identifier;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativePbrProgramTest {
    private static final Identifier ID = Identifier.parse("lumenfx:native_pbr/test_program");
    private static final String VERTEX = """
            #version 330
            void main() {
                gl_Position = ProjMat * ModelViewMat * vec4(Position, 1.0);
            }
            """;
    private static final String FRAGMENT = """
            #version 330
            uniform sampler2D Sampler0;
            out vec4 fragColor;
            void main() {
                vec4 color = texture(Sampler0, texCoord0) * vertexColor * ColorModulator;
                fragColor = apply_fog(color, fogDistance);
            }
            """;
    private static final SceneSurfaceShaderAdapter CAPTURE = new SceneSurfaceShaderAdapter((id, stage) -> null);

    private static NativePbrProgram program() {
        return new NativePbrProgram(ID, Identifier.parse("minecraft:core/block"),
                NativePbrShader.vertex(VERTEX), NativePbrShader.fragment(FRAGMENT, false), FRAGMENT);
    }

    private static LumenRenderPipeline pipeline() {
        return LumenRenderPipeline.builder().withLocation(ID).withVertexShader(ID).withFragmentShader(ID)
                .withShaderDefine("LFX_DECAL_RESPONSE_MASK", 5).build();
    }

    @AfterEach
    void reset() { NativePbrProgram.reset(); }

    @Test
    void wrapsGeneratedColorOnceAndKeepsOriginalGeometryAndDecalIdentity() {
        var program = program();
        program.retain();
        var shaders = CAPTURE.create(pipeline(), SceneSurfaceShaderAdapter.Mode.OPAQUE);
        String vs = shaders.source().get(shaders.vertex(), LumenShaderType.VERTEX);
        String fs = shaders.source().get(shaders.fragment(), LumenShaderType.FRAGMENT);
        assertTrue(vs.contains("lfxPbrPosition") && vs.contains("lfxSurfaceCapture_position"));
        assertTrue(fs.contains("lfxPbrViewNormal") && fs.contains(" * lfxPbrOcclusion"));
        assertTrue(fs.contains("geometryFlags = 141;"));
        assertEquals(1, fs.split("= lfxPbr\\(", -1).length - 1);
        assertTrue(fs.contains("lfxSurfaceCapture_material()"));
        // A valid native shader does not exempt its host from the strict RGB response contract.
        assertThrows(GlslSourceException.class,
                () -> CAPTURE.create(pipeline(), SceneSurfaceShaderAdapter.Mode.OPAQUE, true));
    }

    @Test
    void passthroughStillResolvesTheDynamicVertexAndDoesNotClaimAnOpaqueSurface() {
        var program = program();
        program.retain();
        var shaders = CAPTURE.create(pipeline(), SceneSurfaceShaderAdapter.Mode.TRANSMISSION);
        assertEquals(ID, shaders.vertex());
        assertEquals(program.vertex(), shaders.source().get(ID, LumenShaderType.VERTEX));
        String fragment = shaders.source().get(shaders.fragment(), LumenShaderType.FRAGMENT);
        assertTrue(fragment.contains("LfxPbrSpecular"));
        assertFalse(fragment.contains("lfxSurfaceCapture_material()"));
        assertFalse(fragment.contains("lfxPbrViewNormal"));
    }

    @Test
    void onlyMatchingLiveStagesCanUseRetainedSource() {
        var program = program();
        assertNull(NativePbrProgram.find(pipeline()));
        program.retain();
        assertSame(program, NativePbrProgram.find(pipeline()));
        assertThrows(IllegalStateException.class, program()::retain);
        var other = pipeline().toBuilder().withVertexShader(Identifier.parse("lumenfx:native_pbr/other")).build();
        assertNull(NativePbrProgram.find(other));
        assertThrows(GlslSourceException.class, () -> CAPTURE.create(other, SceneSurfaceShaderAdapter.Mode.IGNORE));
        NativePbrProgram.reset();
        assertThrows(GlslSourceException.class, () -> CAPTURE.create(pipeline(), SceneSurfaceShaderAdapter.Mode.OPAQUE));
    }
}
