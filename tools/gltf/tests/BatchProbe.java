package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import example.BlenderPoseClip;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL45C;

/** Execute with test_gpu_batch.export's pack path. All readback belongs to this standalone probe. */
public final class BatchProbe {
    private static void check(boolean passed, String why) {
        if (!passed) throw new AssertionError(why);
    }

    private static void near(double a, double b) {
        check(Math.abs(a - b) < 2e-5, a + " != " + b);
    }

    private static float[] read(LumenGpuBufferSlice slice) {
        var values = new float[Math.toIntExact(slice.length() / 4)];
        GL45C.glGetNamedBufferSubData(slice.buffer().glHandle(), slice.offset(), values);
        check(GL45C.glGetError() == 0, "OpenGL readback");
        return values;
    }

    private static void compare(float[] data, int start, float[] reference) {
        for (int i = 0; i < reference.length; i++) near(data[start + i], reference[i]);
    }

    private static GltfInstanceAsset repeated(byte[] rows, GltfSkinAsset skin, int count) throws IOException {
        var copies = ByteBuffer.allocate(40 + 64 * count).order(ByteOrder.LITTLE_ENDIAN);
        copies.put(rows, 0, 40).putInt(4, count);
        for (int i = 0; i < count; i++) copies.put(rows, 40 + 64 * (i & 1), 64);
        return GltfInstanceAsset.read(new ByteArrayInputStream(copies.array()), skin);
    }

    private static void distribution(GpuSkinning.Instance group, GltfInstanceAsset batch, StaticMeshGeometry mesh) {
        boolean tint = batch.attributes().containsKey("_COLOR");
        var bound = batch.particleSurface(0, group.placementCount(), mesh, tint ? "_COLOR" : null).withSkin(group);
        float[] fallback = new float[bound.storageFloats() + 12];
        Arrays.fill(fallback, -999);
        bound.copyTo(fallback, 8);
        if (tint) {
            near(fallback[20], 1);
            near(fallback[21], 128.0 / 255);
            near(fallback[22], 0);
            near(fallback[20 + 56 + 3], 64.0 / 255);
        }
        near(fallback[19], mesh.textureCoordinate(0, 0, 0));
        var data = ByteBuffer.allocateDirect(fallback.length * 4).order(ByteOrder.nativeOrder());
        data.asFloatBuffer().put(fallback);
        int flags = ComputeUsage.storageBuffer(LumenGpuBuffer.USAGE_COPY_DST | LumenGpuBuffer.USAGE_COPY_SRC);
        try (var dst = LumenGpu.getDevice().createBuffer(() -> "LFSK group probe", flags, data)) {
            group.setDynamicAreaSampling(true);
            bound.applyPose(dst, 2);
            var result = read(dst.slice());
            float[] xyz = read(group.surface().vertices());
            double[] cdf = new double[bound.triangleCount()];
            for (int face = 0; face < cdf.length; face++) {
                int v = 24 * face;
                double x = xyz[v+8] - xyz[v], y = xyz[v+9] - xyz[v+1], z = xyz[v+10] - xyz[v+2];
                double u = xyz[v+16] - xyz[v], s = xyz[v+17] - xyz[v+1], t = xyz[v+18] - xyz[v+2];
                double area = Math.hypot(Math.hypot(y*t-z*s, z*u-x*t), x*s-y*u);
                cdf[face] = area + (face == 0 ? 0 : cdf[face-1]);
                int at = 12 + face * 28;
                for (int j = 0; j < 3; j++)
                    for (int k = 0; k < 3; k++)
                        near(result[at + 4 + 8*j + k], xyz[v + 8*j + k]);
                for (int k = 1; k < 28; k++) {
                    if (k < 4 || (k-4) % 8 >= 3) near(result[at+k], fallback[at+k]);
                }
            }
            double total = cdf[cdf.length-1];
            for (int i = 0; i < cdf.length; i++) {
                float value = result[12 + i * 28];
                near(value, total > 0 ? cdf[i] / total : (i + 1.0) / cdf.length);
                check(i == 0 || value >= result[12+(i-1)*28], "Non-monotone CDF " + i);
            }
            near(result[0], -999);
            near(result[result.length-1], -999);
        }
    }

    private static void verify(BlenderPoseClip pose, GltfInstanceAsset batch, GltfInstanceAsset many,
                               GltfMorphAsset shapes, StaticMeshGeometry mesh) {
        var anchor = List.of(new GpuSkinning.Anchor(2, 1, 0));
        try (var gpu = GpuSkinning.open(); var resident = pose.upload();
             var one = gpu.uploadPlaced(batch, 0, shapes, List.of());
             var two = gpu.uploadPlaced(batch, 1, shapes, List.of());
             var group = gpu.uploadBatch(batch, 0, 2, shapes, anchor);
             var plain = gpu.uploadBatch(batch, 0, 2, null, List.of());
             var stress = gpu.uploadBatch(many, 0, many.count(), shapes, List.of())) {
            check(group.placementCount() == 2 && !group.sharesTopology(one), "Topology");
            check(gpu.morphStorage().instances() == 4 && gpu.morphStorage().clips() == 1, "Shared shape");
            check(group.triangleCount() == 4, "Expanded indices");
            int[] indices = new int[12];
            GL45C.glGetNamedBufferSubData(group.surface().indices().buffer().glHandle(), 0, indices);
            for (int i = 0; i < indices.length; i++)
                if (i != indices[i]) throw new AssertionError("Expanded indices " + Arrays.toString(indices));
            compare(read(plain.surface().vertices()), 0, read(group.surface().vertices()));
            for (int frame = 0; frame < 3; frame++) {
                double time = .25 * frame;
                for (var actor : List.of(one, two, group)) {
                    actor.sampleMorph(time);
                    if (frame == 1) resident.update(actor, time);
                    else pose.update(actor, time);
                }
                var v = read(group.surface().vertices());
                var t = read(group.tangents());
                compare(v, 0, read(one.surface().vertices()));
                compare(v, 48, read(two.surface().vertices()));
                compare(t, 0, read(one.tangents()));
                compare(t, 24, read(two.tangents()));
                near(v[0], 2.5 + .5 * frame);
                near(v[8], ((3.5 + .5 * frame) * 128 + (2 + .75 * 3) * 127) / 255);
                near(v[16], 3.5);
                near(v[48+16], .5);
                near(t[15], 1);
                near(t[39], -1);
                near(read(group.attachments())[0], v[48]);
                double w = (1 + frame) * .25;
                near(t[13] / t[12], -w * (1 + w*w));
                for (int i = 0; i < 12; i++) {
                    int p = 4*i, n = 8*i + 4;
                    near(t[p]*v[n]+t[p+1]*v[n+1]+t[p+2]*v[n+2], 0);
                    near(t[p]*t[p]+t[p+1]*t[p+1]+t[p+2]*t[p+2], 1);
                }
                distribution(group, batch, mesh);
            }
            stress.sampleMorph(.25);
            resident.update(stress, .25);
            distribution(stress, many, mesh);
            float[] collapsed = new float[pose.asset().jointCount() * 16];
            for (int i = 15; i < collapsed.length; i += 16) collapsed[i] = 1;
            stress.update(collapsed);
            distribution(stress, many, mesh);
            System.out.println("PASS GPU placements=" + many.count() + ", triangles=" + stress.triangleCount()
                    + ", anchors, streamed and resident poses, LFM2 tangents, tint/UV, CDF and collapsed fallback");
        }
    }

    public static void main(String[] args) throws Exception {
        var root = Path.of(args[0]).resolve("assets/qa/lumenfx");
        var folder = root.resolve("skins/rig");
        var bind = Files.readAllBytes(root.resolve("meshes/rig/node_0.lfmesh"));
        var mesh = StaticMeshGeometryLoader.load(bind, Identifier.fromNamespaceAndPath("qa", "rig/node_0"));
        BlenderPoseClip pose;
        try (var input = Files.newInputStream(folder.resolve("node_0.lfpose"))) {
            pose = BlenderPoseClip.read(input, Files.readAllBytes(folder.resolve("node_0.lfskin")), bind);
        }
        var skin = pose.asset();
        byte[] extra = Files.readAllBytes(folder.resolve("node_0.lfattributes"));
        byte[] rows = Files.readAllBytes(folder.resolve("node_0.lfinstances"));
        var batch = GltfInstanceAsset.read(new ByteArrayInputStream(rows), new ByteArrayInputStream(extra), skin);
        check(batch.attributes().get("_ID").value(1,0) == 4294967295.0, "Unsigned ID");
        for (int offset : new int[]{0,4,8,12,44,46,47,48,52,58}) {
            byte[] damaged = extra.clone();
            damaged[offset] = (byte) 255;
            if (offset == 58) Arrays.fill(damaged, 58, 62, (byte) 255);
            try {
                GltfInstanceAsset.read(new ByteArrayInputStream(rows), new ByteArrayInputStream(damaged), skin);
                throw new AssertionError("Accepted corrupted attribute at " + offset);
            } catch (IOException expected) {
                // Each malformed header, type, value and semantic must be rejected.
            }
        }
        GltfMorphAsset shapes;
        try (var input = Files.newInputStream(folder.resolve("node_0.lfmorph"))) {
            shapes = GltfMorphAsset.read(input, skin);
        }
        check(shapes.hasTangents(), "Missing LFM2");
        var many = repeated(rows, skin, 4095);
        GpuSkinning.precompileBatch(true);
        GpuSkinning.precompileBatch(false);
        GpuSkinning.precompileDynamicArea();
        MorphProbe.withDevice(() -> verify(pose, batch, many, shapes, mesh));
    }
}
