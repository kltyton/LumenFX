// SPDX-License-Identifier: GPL-3.0-or-later
package com.kltyton.lumenfx.client.render.gpu.skinning;

import example.BlenderPoseClip;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.zip.ZipFile;
import org.lwjgl.opengl.GL45C;

/** Independent DirectGL comparison with the evaluated meshes written by shapes.py. */
public final class BlenderShapeCheck {
    private static void verify(Path folder, String name) throws Exception {
        var expected = ByteBuffer.wrap(Files.readAllBytes(folder.resolve(name + ".bin")))
                .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        BlenderPoseClip pose;
        GltfMorphAsset shapes;
        try (var source = new ZipFile(folder.resolve(name + ".zip").toFile())) {
            var skin = "assets/qa/lumenfx/skins/" + name;
            var mesh = "assets/qa/lumenfx/meshes/" + name + ".lfmesh";
            pose = BlenderPoseClip.read(source.getInputStream(source.getEntry(skin + ".lfpose")),
                    source.getInputStream(source.getEntry(skin + ".lfskin")).readAllBytes(),
                    source.getInputStream(source.getEntry(mesh)).readAllBytes());
            shapes = GltfMorphAsset.read(source.getInputStream(source.getEntry(skin + ".lfmorph")), pose.asset());
        }
        if (!shapes.hasTangents() || shapes.targetCount() != 3 || shapes.frameCount() != pose.sampleCount()
                || shapes.durationSeconds() != pose.durationSeconds()) throw new AssertionError("LFM2 layout");
        int count = pose.asset().vertexCount();
        if (expected.remaining() != count * pose.sampleCount() * 3) throw new AssertionError("Reference size");
        MorphProbe.withDevice(() -> {
            try (var gpu = GpuSkinning.open(); var resident = pose.upload();
                 var actor = gpu.uploadMorphed(shapes, List.of())) {
                double peak = 0;
                var data = new float[count * 8];
                var tangents = new float[count * 4];
                for (int key = 0; key < pose.sampleCount(); key++) {
                    double seconds = key * pose.stepSeconds();
                    actor.sampleMorph(seconds);
                    resident.update(actor, seconds);
                    GL45C.glGetNamedBufferSubData(actor.surface().vertices().buffer().glHandle(), 0, data);
                    GL45C.glGetNamedBufferSubData(actor.tangents().buffer().glHandle(), 0, tangents);
                    for (int v = 0; v < count; v++) {
                        double dot = 0, n2 = 0, t2 = 0;
                        for (int axis = 0; axis < 3; axis++) {
                            double n = data[8 * v + 4 + axis], t = tangents[4 * v + axis];
                            dot += n * t;
                            n2 += n * n;
                            t2 += t * t;
                            peak = Math.max(peak, Math.abs(data[8 * v + axis] - expected.get()));
                        }
                        if (!(Math.abs(dot) < 1e-5 && Math.abs(n2 - 1) < 1e-5 && Math.abs(t2 - 1) < 1e-5
                                && Math.abs(tangents[4 * v + 3]) == 1)) throw new AssertionError("Tangent basis");
                    }
                }
                if (!(peak < 1e-5)) throw new AssertionError("Position error " + peak);
                System.out.printf("PASS %s frames=%d vertices=%d maxError=%g%n", name, pose.sampleCount(), count, peak);
            }
        });
    }

    public static void main(String[] args) throws Exception {
        verify(Path.of(args[0]), "rigid");
        verify(Path.of(args[0]), "joint");
    }
}
