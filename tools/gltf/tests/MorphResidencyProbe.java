package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.lwjgl.opengl.GL45C;

/** Standalone probe for per-process memory counters. Fences and waits are confined to this test. */
public final class MorphResidencyProbe {
    private static void sample(String phase) {
        GL45C.glFinish();
        System.out.println("begin " + phase + " " + System.currentTimeMillis());
        try {
            Thread.sleep(3200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
        System.out.println("end " + phase + " " + System.currentTimeMillis());
    }

    public static void main(String[] args) throws Exception {
        var root = Path.of(args[0]).resolve("pack/assets/qa/lumenfx/skins/dense");
        var skin = GltfSkinAsset.read(Files.readAllBytes(root.resolve("node_0.lfskin")));
        GltfMorphAsset clip;
        try (var input = Files.newInputStream(root.resolve("node_0.lfmorph"))) {
            clip = GltfMorphAsset.read(input, skin);
        }
        int count = Integer.parseInt(args[1]);
        if (count < 2 || count > 16 || clip.targetCount() != 64 || skin.vertexCount() != 40_401)
            throw new IllegalArgumentException("Expected the dense fixture and 2..16 instances");
        System.out.println(GpuSkinning.class.getResource("GpuSkinning.class"));
        MorphProbe.withDevice(() -> run(clip, count));
    }

    private static void run(GltfMorphAsset clip, int count) {
        var host = (DirectGlLumenGpuBackend) LumenGpu.backend();
        try (var gpu = GpuSkinning.open()) {
            sample("empty");
            var instances = new GpuSkinning.Instance[count];
            for (int i = 0; i < count; i++) {
                instances[i] = gpu.uploadMorphed(clip, List.of());
                float[] weights = new float[64];
                weights[i] = .5f;
                instances[i].setMorphWeights(weights);
                instances[i].surface();
                if (i == 0) sample("first");
            }
            sample("all");
            for (int i = 0; i < count - 1; i++) instances[i].close();
            host.drainFencedTasks();
            instances[count - 1].setMorphWeights(new float[64]);
            instances[count - 1].surface();
            sample("last");
        }
        host.drainFencedTasks();
        sample("closed");
    }
}
