package com.kltyton.lumenfx.client.render.gpu.skinning;

import example.BlenderPoseClip;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import org.lwjgl.opengl.GL45C;

/** Real GL check of the rigid, instanced animation baked by test_instances.export(). */
public final class PlacementProbe {
    private static void reject(BlenderPoseClip source, byte[] data) {
        try {
            source.readPlacements(new ByteArrayInputStream(data));
            throw new AssertionError("Bad placement accepted");
        } catch (IOException expected) {
            // Refused during offline preparation.
        }
    }

    private static void near(float value, double expected) {
        if (!(Math.abs(value - expected) <= 2e-5)) throw new AssertionError(value + " != " + expected);
    }

    private static void verify(GpuSkinning.Surface surface, int frame, boolean rotated) {
        float[] values = new float[48];
        var buffer = surface.vertices();
        GL45C.glGetNamedBufferSubData(buffer.buffer().glHandle(), buffer.offset(), values);
        double x = .5 * (1 + frame), weight = .25 * (1 + frame);
        for (int vertex = 0; vertex < 6; vertex++) {
            int p = vertex * 8;
            int u = vertex % 3 == 1 ? 1 : 0;
            int v = vertex % 3 == 2 ? 1 : 0;
            near(values[p], x + (rotated ? -2 - 3 * v : 2 + u));
            near(values[p + 1], rotated ? 2 * u : -1 - v);
            near(values[p + 2], (rotated ? 4 : 3) + 2 * u * weight);
            double slope = (vertex < 3 ? -2 * weight : weight) * (rotated ? .5 : 1);
            double norm = Math.hypot(1, slope);
            near(values[p + 4], rotated ? 0 : slope / norm);
            near(values[p + 5], rotated ? slope / norm : 0);
            near(values[p + 6], 1 / norm);
        }
    }

    public static void main(String[] args) throws Exception {
        Path root = Path.of(args[0]).resolve("assets/qa/lumenfx");
        Path folder = root.resolve("skins/rig");
        BlenderPoseClip source;
        try (var input = Files.newInputStream(folder.resolve("node_0.lfpose"))) {
            source = BlenderPoseClip.read(input, Files.readAllBytes(folder.resolve("node_0.lfskin")),
                    Files.readAllBytes(root.resolve("meshes/rig/node_0.lfmesh")));
        }
        GltfMorphAsset asset;
        try (var input = Files.newInputStream(folder.resolve("node_0.lfmorph"))) {
            asset = GltfMorphAsset.read(input, source.asset());
        }
        byte[] data = Files.readAllBytes(folder.resolve("node_0.lfinstances"));
        reject(source, Arrays.copyOf(data, data.length - 1));
        reject(source, Arrays.copyOf(data, data.length + 1));
        for (int offset : new int[]{0, 4, 8, 40, 52}) {
            var bad = data.clone();
            Arrays.fill(bad, offset, offset + 4, (byte) 255);
            reject(source, bad);
        }
        var layout = source.readPlacements(new ByteArrayInputStream(data));
        if (layout.count() != 2) throw new AssertionError("Unexpected instance count");
        var left = layout.clip(0);
        var right = layout.clip(1);
        if (left.asset() != right.asset()) throw new AssertionError("Bind data duplicated");
        MorphProbe.withDevice(() -> {
            try (var gpu = GpuSkinning.open(); var resident = right.upload();
                 var a = gpu.uploadMorphed(asset, List.of()); var b = gpu.uploadMorphed(asset, List.of())) {
                if (gpu.morphStorage().clips() != 1 || gpu.morphStorage().instances() != 2)
                    throw new AssertionError("Expected one shared shape");
                for (int frame = 0; frame < 3; frame++) {
                    double time = frame * .25;
                    a.sampleMorph(time);
                    b.sampleMorph(time);
                    left.update(a, time);
                    resident.update(b, time);
                    verify(a.surface(), frame, false);
                    verify(b.surface(), frame, true);
                }
                System.out.println(gpu.morphStorage());
            }
        });
        System.out.println("PASS LFI1, streamed mirror and resident scaled rotation, parents, 36 vertices and normals");
    }
}
