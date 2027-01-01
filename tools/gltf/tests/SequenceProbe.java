package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.render.mesh.StaticMeshBuffers;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshAssetLoader;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.gpu.LumenGpu;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.PackLocationInfo;
import net.minecraft.server.packs.PackType;
import net.minecraft.server.packs.PathPackResources;
import net.minecraft.server.packs.repository.PackSource;
import net.minecraft.server.packs.resources.MultiPackResourceManager;
import static org.lwjgl.opengl.GL45C.*;

/** Run with the folder produced by test_sequence.export. No window, world or client involved. */
public final class SequenceProbe {
    private static final int SIDE = 32;

    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }

    private static GltfMeshSequence load(Path pack) throws IOException {
        var source = new PathPackResources(new PackLocationInfo("qa", Component.literal("qa"),
                PackSource.DEFAULT, Optional.empty()), pack);
        var id = Identifier.parse("qa:spray");
        try (var resources = new MultiPackResourceManager(PackType.CLIENT_RESOURCES, List.of(source));
             var input = resources.getResourceOrThrow(Identifier.parse("qa:lumenfx/effects/spray.json")).openAsReader()) {
            var effect = EffectJson.read(JsonParser.parseReader(input).getAsJsonObject(),
                    key -> { throw new AssertionError(key); },
                    key -> StaticMeshAssetLoader.load(resources, key, path -> StaticMeshGeometryLoader.load(resources, path)));
            check(effect.emitters().size() == 4 && effect.materials().size() == 2, "Native resource");
            var asset = GltfMeshSequence.load(resources, id);
            check(asset.frameCount() == 5 && asset.meshCount() == 3 && asset.residentBytes() == 1164, "Header");
            check(asset.mesh(0).vertexCount() == 3 && asset.mesh(1).vertexCount() == 4, "Vertex count");
            check(asset.mesh(1).index(2) == 2 && asset.mesh(2).index(2) == 3, "Rewired topology");
            check(asset.frameAt(.25, false) == 1 && asset.frameAt(.375, false) == 2, "Boundary");
            check(asset.frameAt(-.5, true) == 3 && asset.frameAt(-.5, false) == 0, "Reverse");
            check(asset.frameAt(1, true) == 0 && asset.frameAt(1, false) == 4, "Loop");
            check(asset.meshIndex(3) == -1 && asset.meshIndex(1) == asset.meshIndex(4), "Empty or duplicate");
            check(asset.particleSurface(0, slot -> true).triangleCount() == 1, "Particle triangle");
            var surface = asset.particleSurface(1, slot -> true);
            float[] triangles = new float[surface.storageFloats()];
            surface.copyTo(triangles, 0);
            check(surface.triangleCount() == 2 && triangles[4] == .5f && triangles[32] == 1f, "Area CDF");
            check(asset.particleSurface(2, "blue_edge"::equals).triangleCount() == 1, "Material filter");
            byte[] index = Files.readAllBytes(pack.resolve("assets/qa/lumenfx/meshes/spray.lfsequence"));
            for (int offset : new int[]{0, 7, 11, 15, 16, 20, 24, 28, 32, 175, 176, 187, 211}) {
                byte[] bad = index.clone();
                bad[offset] ^= (byte) 255;
                try {
                    GltfMeshSequence.read(new ByteArrayInputStream(bad), id, path -> resources.getResourceOrThrow(path).open());
                    throw new AssertionError("Accepted damaged LFQ1 at byte " + offset);
                } catch (IOException expected) {
                    // The reader must reject stale digests, dimensions, section estimates and invalid times.
                }
            }
            System.out.println("PASS native effect, LFQ1 mesh links, schedule, CDF, sections and corruption");
            return asset;
        }
    }

    private static void stage(int program, int type, String text) {
        int shader = glCreateShader(type);
        glShaderSource(shader, text);
        glCompileShader(shader);
        check(glGetShaderi(shader, GL_COMPILE_STATUS) != 0, glGetShaderInfoLog(shader));
        glAttachShader(program, shader);
        glDeleteShader(shader);
    }

    private static void draw(List<StaticMeshBuffers.Chunk> chunks, int texture, int channel) {
        glClear(GL_COLOR_BUFFER_BIT);
        for (var chunk : chunks) {
            glTextureBuffer(texture, GL_RGBA32F, chunk.vertices().glHandle());
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, chunk.info().glHandle());
            glBindBuffer(GL_ELEMENT_ARRAY_BUFFER, chunk.indices().glHandle());
            glDrawElements(GL_TRIANGLES, chunk.indexCount(), GL_UNSIGNED_INT, 0L);
        }
        float[] pixels = new float[SIDE * SIDE * 4];
        glReadPixels(0, 0, SIDE, SIDE, GL_RGBA, GL_FLOAT, pixels);
        int[] count = new int[3];
        for (int i = 0; i < pixels.length; i += 4)
            for (int k = 0; k < 3; k++) if (pixels[i+k] > .8f) count[k]++;
        for (int k = 0; k < 3; k++) {
            int n = count[k];
            check(k != channel ? n == 0 : k == 0 ? n == 496 || n == 528 : n == SIDE * SIDE,
                    "Expected channel " + channel + ", got " + k + " = " + n);
        }
        System.out.println("  sections=" + chunks.size() + " red=" + count[0] + " green=" + count[1] + " blue=" + count[2]);
    }

    private static void render(GltfMeshSequence asset) {
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        try {
            asset.upload(encoder, asset.residentBytes()-1);
            throw new AssertionError("Budget accepted");
        } catch (IllegalArgumentException expected) {
            check(expected.getMessage().contains("budget"), "Wrong failure");
        }
        var gpu = asset.upload(encoder, asset.residentBytes());
        encoder.submit();
        int program = glCreateProgram(), vao = glCreateVertexArrays();
        int surface = glCreateTextures(GL_TEXTURE_2D), stream = glCreateTextures(GL_TEXTURE_BUFFER);
        int target = glCreateFramebuffers();
        try (gpu) {
            stage(program, GL_VERTEX_SHADER, """
                    #version 450 core
                    layout(binding=0) uniform samplerBuffer mesh;
                    layout(std140,binding=0) uniform Layout { ivec4 info; };
                    out vec4 tint;
                    void main() {
                        int i = gl_VertexID * info.x;
                        gl_Position = vec4(texelFetch(mesh,i).xyz, 1.);
                        tint = texelFetch(mesh,i+3);
                    }
                    """);
            stage(program, GL_FRAGMENT_SHADER, """
                    #version 450 core
                    in vec4 tint;
                    out vec4 color;
                    void main() { color = tint; }
                    """);
            glLinkProgram(program);
            check(glGetProgrami(program, GL_LINK_STATUS) != 0, glGetProgramInfoLog(program));
            glUseProgram(program);
            glBindVertexArray(vao);
            glTextureStorage2D(surface, 1, GL_RGBA8, SIDE, SIDE);
            glNamedFramebufferTexture(target, GL_COLOR_ATTACHMENT0, surface, 0);
            glBindFramebuffer(GL_FRAMEBUFFER, target);
            check(glCheckFramebufferStatus(GL_FRAMEBUFFER) == GL_FRAMEBUFFER_COMPLETE, "Framebuffer");
            glBindTextureUnit(0, stream);
            glViewport(0, 0, SIDE, SIDE);
            glClearColor(0, 0, 0, 0);
            int[] channels = {0, 1, 2, -1, 1};
            long bytes = 0;
            for (int i = 0; i < asset.frameCount(); i++) {
                var chunks = gpu.chunks(i == 0 ? 0 : asset.endTime(i-1), false);
                draw(chunks, stream, channels[i]);
                if (i < 3) for (var chunk : chunks)
                    bytes += chunk.indices().size() + chunk.vertices().size() + chunk.info().size();
            }
            check(bytes == asset.residentBytes(), "Measured GPU storage " + bytes);
            check(gpu.chunks(.25, true) == gpu.chunks(.75, true), "Repeated snapshot reuploaded");
            check(glGetError() == 0, "Unexpected GL error");
        } finally {
            glBindFramebuffer(GL_FRAMEBUFFER, 0);
            glUseProgram(0);
            glDeleteProgram(program);
            glDeleteFramebuffers(target);
            glDeleteTextures(stream);
            glDeleteTextures(surface);
            glDeleteVertexArrays(vao);
        }
        gpu.close();
        try {
            gpu.chunks(0, false);
            throw new AssertionError("Use after close");
        } catch (IllegalStateException expected) {
            System.out.println("PASS indexed GL render, aliases, 1164-byte resident budget, close");
        }
    }

    public static void main(String[] args) throws IOException {
        var sequence = load(Path.of(args[0]));
        MorphProbe.withDevice(() -> render(sequence));
    }
}
