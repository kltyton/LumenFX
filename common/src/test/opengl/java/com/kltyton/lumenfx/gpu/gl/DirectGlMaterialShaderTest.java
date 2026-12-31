package com.kltyton.lumenfx.gpu.gl;

import static org.junit.jupiter.api.Assertions.*;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.material.vertex.MaterialVertexShaders;
import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceScanner;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderDefines;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

final class DirectGlMaterialShaderTest {
    @Test
    void rendererAndVertexMaterialAreExpandedBeforeCompositionAndDefinesFollowOnce() {
        var source = DirectGlLumenGpuBackend.shaderSource(id -> {
            if (id.toString().equals("lumenfx:shaders/fire/vertex_material.vsh")) return """
                    #version 330
                    #moj_import "local.glsl"
                    #moj_import <lumenfx:material_view.glsl>
                    vec3 materialDirection() { return MaterialCamera.xyz; }
                    """;
            if (id.toString().equals("lumenfx:shaders/fire/local.glsl"))
                return "#moj_import <lumenfx:material_view.glsl>\n";
            return readResource(id.getNamespace(), id.getPath());
        });
        var shaders = new MaterialVertexShaders(source);
        var variant = shaders.create(LumenFx.id("core/instance_sprite"), LumenFx.id("fire/vertex_material"));
        var composed = shaders.get(variant, LumenShaderType.VERTEX);
        assertNotNull(composed);
        assertFalse(composed.contains("#moj_import"));
        assertTrue(composed.contains("uniform Projection"));
        assertTrue(composed.contains("uniform MaterialView"));
        assertEquals(composed.indexOf("uniform MaterialView"), composed.lastIndexOf("uniform MaterialView"));
        assertEquals(1, GlslSourceScanner.functions(composed, "main").size());
        assertTrue(composed.indexOf("vec3 materialDirection()") < composed.indexOf("void main("));
        var defines = LumenShaderDefines.builder().define("LFX_VERTEX_MATERIAL", 1).build();
        String ready = DirectGlShaderPreprocessor.preprocess(composed, variant, defines,
                id -> fail("Unexpected second import of " + id));
        assertTrue(ready.startsWith("#version 330\n#define LFX_VERTEX_MATERIAL 1\n"));
        assertEquals(ready.indexOf("#define LFX_VERTEX_MATERIAL"), ready.lastIndexOf("#define LFX_VERTEX_MATERIAL"));
    }

    @Test
    void fragmentTransformsSeeExpandedSourceAndMissingImportsStillFail() {
        var source = DirectGlLumenGpuBackend.shaderSource(id -> switch (id.getPath()) {
            case "shaders/demo.fsh" -> "#version 330\n#moj_import <minecraft:projection.glsl>\nvoid main() {}\n";
            case "shaders/missing.vsh" -> "#version 330\n#moj_import <demo:missing.glsl>\n";
            default -> null;
        });
        var fragment = source.get(LumenFx.id("demo"), LumenShaderType.FRAGMENT);
        assertNotNull(fragment);
        GlslSourceScanner.header(fragment);
        assertTrue(fragment.contains("uniform Projection"));
        assertNull(source.get(LumenFx.id("absent"), LumenShaderType.VERTEX));
        var error = assertThrows(IllegalStateException.class,
                () -> source.get(LumenFx.id("missing"), LumenShaderType.VERTEX));
        assertTrue(error.getMessage().contains("demo:shaders/include/missing.glsl"));
    }

    private static String readResource(String namespace, String resource) {
        var path = Path.of("common/src/main/resources/assets", namespace, resource);
        try {
            return Files.isRegularFile(path) ? Files.readString(path) : null;
        } catch (IOException error) {
            throw new UncheckedIOException(error);
        }
    }
}
