package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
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
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL45C;

/** Independent desktop test. Use test_morph.export to produce a two-primitive fixture. */
public final class MorphProbe {
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void near(float actual, double expected) {
        require(Math.abs(actual - expected) < 2e-5, "Got " + actual + ", expected " + expected);
    }

    private static float[] download(LumenGpuBuffer buffer, int count) {
        var values = new float[count];
        GL45C.glGetNamedBufferSubData(buffer.glHandle(), 0, values);
        require(GL45C.glGetError() == 0, "GL readback");
        return values;
    }

    private static void check(GpuSkinning.Instance instance, float x, float weight) {
        var values = download(instance.surface().vertices().buffer(), 48);
        for (int i = 0; i < 6; i++) {
            int offset = i * 8;
            near(values[offset], x + (i % 3 == 1 ? 1 : 0));
            near(values[offset + 1], i % 3 == 2 ? 1 : 0);
            near(values[offset + 2], 3 + (i % 3 == 1 ? 2 * weight : 0));
            float nx = i < 3 ? -2 * weight : weight;
            double norm = Math.sqrt(1 + nx * nx);
            near(values[offset + 4], nx / norm);
            near(values[offset + 5], 0);
            near(values[offset + 6], 1 / norm);
        }
        var anchor = download(instance.attachments().buffer(), 8);
        near(anchor[0], x + .25);
        near(anchor[2], 3 + .5 * weight);
    }

    private static void reject(byte[] data, GltfSkinAsset skin) throws Exception {
        try {
            GltfMorphAsset.read(new ByteArrayInputStream(data), skin);
            throw new AssertionError("Accepted damaged LFM1");
        } catch (IOException expected) {
            System.out.println("Rejected " + expected.getMessage());
        }
    }

    private static void verify(BlenderPoseClip pose, GltfMorphAsset shapes) {
        var anchors = List.of(new GpuSkinning.Anchor(0, .25f, .25f));
        try (var gpu = GpuSkinning.open(); var resident = pose.upload();
             var prev = gpu.uploadMorphed(shapes, anchors); var current = gpu.uploadMorphed(shapes, anchors)) {
            check(prev, .5f, .25f);
            var bound = pose.asset().restSurface().withSkin(current);
            for (int i = 0; i < 3; i++) {
                double time = .25 * i;
                current.sampleMorph(time);
                if ((i & 1) == 0) pose.update(current, time);
                else resident.update(current, time);
                check(current, .5f * (i + 1), .25f * (i + 1));
            }
            resident.update(current, .25);
            float[] weights = {-.5f};
            current.setMorphWeights(weights);
            weights[0] = 0;
            check(current, 1, -.5f);
            for (var bad : List.of(new float[0], new float[]{Float.NaN}, new float[]{Float.POSITIVE_INFINITY})) {
                try {
                    current.setMorphWeights(bad);
                    throw new AssertionError("Accepted invalid weights");
                } catch (IllegalArgumentException expected) {
                    check(current, 1, -.5f);
                }
            }
            current.sampleMorph(99);
            check(current, 1, .75f);
            check(prev, .5f, .25f);
            int usage = LumenGpuBuffer.USAGE_STORAGE | LumenGpuBuffer.USAGE_COPY_DST;
            int size = current.collisionFloats();
            var data = ByteBuffer.allocateDirect(bound.storageFloats() * 4).order(ByteOrder.nativeOrder());
            float[] packed = new float[bound.storageFloats()];
            bound.copyTo(packed, 0);
            data.asFloatBuffer().put(packed);
            try (var surface = LumenGpu.getDevice().createBuffer(() -> "Spawn", usage, data);
                 var bvh = LumenGpu.getDevice().createBuffer(() -> "Collision", usage, size * 4)) {
                bound.applyPose(surface, 0);
                var xyz = download(surface, packed.length);
                near(xyz[16], 2);
                near(xyz[18], 4.5);
                require(current.writeSweptNodes(prev, bvh.slice()) == 1, "Unexpected page count");
                var nodes = download(bvh, size);
                near(nodes[5 * 4 + 2], 3.5);
                near(nodes[8 * 4], .5);
                near(nodes[8 * 4 + 2], 1);
            }
            current.sampleMorph(-1);
            check(current, 1, .25f);
            try (var plain = gpu.upload(pose.asset())) {
                near(download(plain.surface().vertices().buffer(), 48)[10], 3.5);
            }
        }
    }

    public static void main(String[] args) throws Exception {
        var root = Path.of(args[0]).resolve("assets/qa/lumenfx");
        var skins = root.resolve("skins/rig");
        byte[] skin = Files.readAllBytes(skins.resolve("node_0.lfskin"));
        byte[] mesh = Files.readAllBytes(root.resolve("meshes/rig/node_0.lfmesh"));
        byte[] data = Files.readAllBytes(skins.resolve("node_0.lfmorph"));
        BlenderPoseClip pose;
        try (var in = Files.newInputStream(skins.resolve("node_0.lfpose"))) {
            pose = BlenderPoseClip.read(in, skin, mesh);
        }
        var morph = GltfMorphAsset.read(new ByteArrayInputStream(data), pose.asset());
        require(morph.frameCount() == 3 && morph.targetCount() == 1 && morph.durationSeconds() == .75, "LFM1 header");
        reject(Arrays.copyOf(data, data.length - 1), pose.asset());
        reject(Arrays.copyOf(data, data.length + 1), pose.asset());
        for (int offset : new int[] {0, 4, 8, 12, 16, 24, 56, 68, 74}) {
            byte[] bad = data.clone();
            Arrays.fill(bad, offset, offset + (offset == 16 ? 8 : 4), (byte) 255);
            reject(bad, pose.asset());
        }
        withDevice(() -> verify(pose, morph));
        System.out.println("PASS LFM1 -> streamed and resident poses, two normals, anchor, particle and collider");
    }

    static void withDevice(Runnable scene) {
        GpuSkinning.precompileMorph();
        require(GLFW.glfwInit(), "GLFW");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        long window = GLFW.glfwCreateWindow(1, 1, "LFM1", 0, 0);
        require(window != 0, "No GL context");
        try {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(GL45C.glGetString(GL45C.GL_RENDERER));
            var thread = Thread.currentThread();
            var backend = new DirectGlLumenGpuBackend(new DirectGlLumenGpuBackend.HostHooks() {
                public boolean isOnRenderThread() { return Thread.currentThread() == thread; }
                public String loadTextResource(Identifier id) { return null; }
                public LumenRenderTarget wrapMainRenderTarget() { throw new UnsupportedOperationException(); }
            });
            LumenGpu.install(backend);
            scene.run();
            backend.drainFencedTasks();
            require(GL45C.glGetError() == 0, "GL shutdown");
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}
