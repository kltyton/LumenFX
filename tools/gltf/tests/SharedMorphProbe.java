package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.lwjgl.opengl.GL45C;

/** Exercise a dense clip shared across instances. Only this standalone probe reads back. */
public final class SharedMorphProbe {
    private static final long DATA = 63_025_560L + 2_243_208L;

    private static GltfMorphAsset read(Path path, GltfSkinAsset skin) throws IOException {
        try (var input = Files.newInputStream(path)) {
            return GltfMorphAsset.read(input, skin);
        }
    }

    public static void main(String[] args) throws Exception {
        var root = Path.of(args[0]).resolve("pack/assets/qa/lumenfx/skins/dense");
        var skin = GltfSkinAsset.read(Files.readAllBytes(root.resolve("node_0.lfskin")));
        var file = root.resolve("node_0.lfmorph");
        var first = read(file, skin);
        var reload = read(file, skin);
        MorphProbe.withDevice(() -> verify(first, reload));
    }

    private static void storage(GpuSkinning gpu, int clips, int users) {
        var state = gpu.morphStorage();
        if (!state.equals(new GpuSkinning.MorphStorage(clips, users, clips * DATA, (users - clips) * DATA))) {
            throw new AssertionError("Bad sharing at " + clips + "/" + users + ": " + state);
        }
    }

    private static void reject(GpuSkinning gpu, GltfMorphAsset asset) {
        try {
            gpu.uploadMorphed(asset, List.of(new GpuSkinning.Anchor(80_000, 0, 1)));
            throw new AssertionError("Accepted an out-of-bounds triangle");
        } catch (IllegalArgumentException expected) {
            if (!expected.getMessage().contains("attachment triangle")) throw expected;
        }
    }

    private static void pose(GpuSkinning.Instance instance, float weight) {
        float[] weights = new float[64];
        weights[0] = weight;
        instance.setMorphWeights(weights);
        instance.surface();
    }

    private static void verifyPose(GpuSkinning.Instance instance, float weight) {
        var vertices = instance.surface().vertices();
        float[] vertex = new float[8];
        GL45C.glGetNamedBufferSubData(vertices.buffer().glHandle(), vertices.offset() + 50 * 32L, vertex);
        if (vertex[0] != 50 || vertex[1] != 0 || !(Math.abs(vertex[2] - weight * .04 * Math.sin(1.5)) < 1e-6)) {
            throw new AssertionError("Unexpected position for " + weight + ": " + vertex[2]);
        }
    }

    private static void verify(GltfMorphAsset asset, GltfMorphAsset reload) {
        var host = (DirectGlLumenGpuBackend) LumenGpu.backend();
        try (var gpu = GpuSkinning.open()) {
            reject(gpu, asset);
            storage(gpu, 0, 0);
            var group = new GpuSkinning.Instance[16];
            for (int i = 0; i < group.length; i++) {
                group[i] = gpu.uploadMorphed(asset, List.of());
                pose(group[i], i - 8);
                storage(gpu, 1, i + 1);
            }
            reject(gpu, asset);
            reject(gpu, reload);
            storage(gpu, 1, 16);
            System.out.println(gpu.morphStorage());
            for (int i = 0; i < group.length; i++) verifyPose(group[i], i - 8);
            try (var other = GpuSkinning.open(); var peer = other.uploadMorphed(asset, List.of());
                 var different = gpu.uploadMorphed(reload, List.of())) {
                storage(other, 1, 1);
                storage(gpu, 2, 17);
                for (int i = 0; i < 15; i++) {
                    group[i].close();
                    group[i].close();
                    storage(gpu, 2, 16 - i);
                }
                host.drainFencedTasks();
                pose(group[15], -3);
                verifyPose(group[15], -3);
                group[15].close();
                storage(gpu, 1, 1);
                host.drainFencedTasks();
                pose(peer, 2);
                pose(different, -2);
                verifyPose(peer, 2);
                verifyPose(different, -2);
            }
            storage(gpu, 0, 0);
            try (var back = gpu.uploadMorphed(asset, List.of())) {
                storage(gpu, 1, 1);
                pose(back, 1);
                verifyPose(back, 1);
            }
            storage(gpu, 0, 0);
            System.out.println("PASS independent weights, first/last release, rejected uploads, reload, two sessions, reacquisition");
        }
    }
}
