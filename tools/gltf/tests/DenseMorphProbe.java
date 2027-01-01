package com.kltyton.lumenfx.client.render.gpu.skinning;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.List;
import org.lwjgl.opengl.GL45C;

/** Independent desktop timing for a shared-vertex surface, no particle or triangle proxy allocation. */
public final class DenseMorphProbe {
    private static final int FRAMES = 256;
    private static final int WARMUP = 32;

    public static void main(String[] args) throws Exception {
        Path folder = Path.of(args[0]);
        var root = folder.resolve("pack/assets/qa/lumenfx/skins/dense");
        var skin = GltfSkinAsset.read(Files.readAllBytes(root.resolve("node_0.lfskin")));
        GltfMorphAsset clip;
        try (var stream = Files.newInputStream(root.resolve("node_0.lfmorph"))) {
            clip = GltfMorphAsset.read(stream, skin);
        }
        if (clip.targetCount() != 64 || skin.vertexCount() != 40401 || skin.indexCount() != 240000)
            throw new IllegalArgumentException("Expected the dense sheet fixture");
        var values = ByteBuffer.wrap(Files.readAllBytes(folder.resolve("controls.bin")))
                .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        if (values.remaining() != FRAMES * clip.targetCount()) throw new IllegalArgumentException("Controls");
        float[][] weights = new float[FRAMES][clip.targetCount()];
        for (var sample : weights) values.get(sample);
        var output = new byte[skin.vertexCount() * 32];
        var elapsed = new StringBuilder();
        MorphProbe.withDevice(() -> measure(clip, weights, output, elapsed));
        Files.write(folder.resolve("surface.bin"), output, StandardOpenOption.CREATE_NEW);
        Files.writeString(folder.resolve("elapsed.ns"), elapsed, StandardOpenOption.CREATE_NEW);
    }

    private static void measure(GltfMorphAsset clip, float[][] weights, byte[] output, StringBuilder elapsed) {
        int[] queries = new int[FRAMES];
        try (var session = GpuSkinning.open(); var instance = session.uploadMorphed(clip, List.of())) {
            for (int i = 0; i < WARMUP; i++) {
                instance.setMorphWeights(weights[i]);
                instance.surface();
            }
            GL45C.glGenQueries(queries);
            for (int i = 0; i < FRAMES; i++) {
                instance.setMorphWeights(weights[i]);
                GL45C.glBeginQuery(GL45C.GL_TIME_ELAPSED, queries[i]);
                try {
                    instance.surface();
                } finally {
                    GL45C.glEndQuery(GL45C.GL_TIME_ELAPSED);
                }
            }
            // Collect only after all updates. Read the last mesh outside the measured intervals.
            for (int query : queries) {
                long ns = GL45C.glGetQueryObjectui64(query, GL45C.GL_QUERY_RESULT);
                if (ns <= 0) throw new AssertionError("No timer result");
                elapsed.append(ns).append('\n');
            }
            var result = ByteBuffer.allocateDirect(output.length);
            var vertices = instance.surface().vertices();
            GL45C.glGetNamedBufferSubData(vertices.buffer().glHandle(), vertices.offset(), result);
            result.get(output);
        } finally {
            GL45C.glDeleteQueries(queries);
        }
    }
}
