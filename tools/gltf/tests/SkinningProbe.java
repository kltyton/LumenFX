package com.kltyton.lumenfx.client.render.gpu.skinning;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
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

/** Standalone test host. Compile outside Minecraft with the DirectGL adapter on the test classpath. */
public final class SkinningProbe {
    private static void require(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }

    private static void check(GpuSkinning.Surface surface, float x, float scale) {
        var data = new float[24];
        GL45C.glGetNamedBufferSubData(surface.vertices().buffer().glHandle(), 0, data);
        float a = (float) (1 / Math.sqrt(1 + scale * scale));
        float nx = -Math.signum(scale) * a, nz = Math.abs(scale) * a;
        var expected = new float[] {x,0,3,1,nx,0,nz,0, x+scale,0,4,1,nx,0,nz,0, x,1,3,1,nx,0,nz,0};
        for (int i = 0; i < data.length; i++) {
            require(Math.abs(data[i] - expected[i]) < 1e-5, "Unexpected result at " + i + ": " + Arrays.toString(data));
        }
        require(GL45C.glGetError() == 0, "OpenGL error");
        System.out.println("Surface " + Arrays.toString(data));
    }

    private static void particlePose(ParticleSurface bound, float x, float scale) {
        int start = 11; // not a storage-aligned offset on common devices
        float[] source = new float[start * 4 + bound.storageFloats() + 13];
        Arrays.fill(source, -77.5f);
        bound.copyTo(source, start * 4);
        var bytes = ByteBuffer.allocateDirect(source.length * 4).order(ByteOrder.nativeOrder());
        bytes.asFloatBuffer().put(source);
        try (var buffer = LumenGpu.getDevice().createBuffer(() -> "Packed surface with guards",
                LumenGpuBuffer.USAGE_STORAGE | LumenGpuBuffer.USAGE_COPY_DST, bytes)) {
            bound.applyPose(buffer, start);
            var result = new float[source.length];
            GL45C.glGetNamedBufferSubData(buffer.glHandle(), 0, result);
            float[] xyz = {x,0,3, x+scale,0,4, x,1,3};
            for (int i = 0; i < 3; i++) System.arraycopy(xyz, 3*i, source, start*4 + 8 + 8*i, 3);
            for (int i = 0; i < result.length; i++) {
                require(Math.abs(result[i] - source[i]) < 1e-5, "Triangle or guard " + i + " got " + result[i]);
            }
            require(GL45C.glGetError() == 0, "Particle pose GL error");
        }
        System.out.println("PASS GPU packed triangle, XYZ only, x=" + x + " scale=" + scale);
    }

    private static void reject(byte[] data) {
        try {
            GltfSkinAsset.read(data);
            throw new AssertionError("Accepted corrupt skin");
        } catch (IOException expected) {
            System.out.println("Rejected " + expected.getMessage());
        }
    }

    private static void checkPoints(GpuSkinning.Instance instance, float x, float scale) {
        var data = new float[16];
        GL45C.glGetNamedBufferSubData(instance.attachments().buffer().glHandle(), 0, data);
        float[] expected = {x + .25f * scale, .5f, 3.25f, 1, x, 0, 3, 1};
        for (int i = 0; i < expected.length; i++) {
            require(Math.abs(data[i + (i / 4) * 4] - expected[i]) < 1e-5, "Attachment " + Arrays.toString(data));
        }
        System.out.println("Attached " + Arrays.toString(data));
    }

    private static void dump(ByteBuffer binary, Path path) throws IOException {
        if (!binary.hasRemaining()) return;
        byte[] bytes = new byte[binary.remaining()];
        binary.get(bytes);
        Files.write(path, bytes);
    }

    public static void main(String[] args) throws Exception {
        byte[] data = Files.readAllBytes(Path.of(args[0]));
        var asset = GltfSkinAsset.read(data);
        require(asset.vertexCount() == 3 && asset.jointCount() == 1 && asset.jointNode(0) == 1
                && asset.indexCount() == 3, "Expected skin from test_gltf.fixture at t=.5");
        reject(Arrays.copyOf(data, data.length - 1));
        reject(Arrays.copyOf(data, data.length + 1));
        for (int offset : new int[]{4,8,28,168,252,256,data.length - 4}) {
            byte[] corrupt = data.clone();
            ByteBuffer.wrap(corrupt).putInt(offset, -1);
            reject(corrupt);
        }
        GpuSkinning.precompile();
        var pair = SkinKernels.compile();
        for (var program : List.of(pair.palette(), pair.deform(), pair.attach(), pair.positions())) {
            dump(program.vulkanSpirv(), Path.of(args[1], program.name() + ".vk.spv"));
            dump(program.openglSpirv(), Path.of(args[1], program.name() + ".gl.spv"));
        }
        require(GLFW.glfwInit(), "GLFW init failed");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        long window = GLFW.glfwCreateWindow(1, 1, "LFSK", 0, 0);
        require(window != 0, "No GL context");
        try {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(GL45C.glGetString(GL45C.GL_RENDERER) + " " + GL45C.glGetString(GL45C.GL_VERSION));
            var thread = Thread.currentThread();
            var backend = new DirectGlLumenGpuBackend(new DirectGlLumenGpuBackend.HostHooks() {
                public boolean isOnRenderThread() { return Thread.currentThread() == thread; }
                public String loadTextResource(Identifier id) { return null; }
                public LumenRenderTarget wrapMainRenderTarget() { throw new UnsupportedOperationException(); }
            });
            LumenGpu.install(backend);
            GpuSkinning.Surface surface;
            GpuSkinning.Instance instance;
            try (var gpu = GpuSkinning.open()) {
                instance = gpu.upload(asset, List.of(new GpuSkinning.Anchor(0, .25f, .25f),
                        new GpuSkinning.Anchor(0, 1, 0)));
                var bound = asset.restSurface().withSkin(instance);
                particlePose(bound, 1, 1);
                surface = instance.surface();
                check(surface, 1, 1);
                checkPoints(instance, 1, 1);
                float[] changed = asset.exampleWorldMatrices();
                changed[12] += 1;
                changed[0] = -2;
                check(instance.update(changed), 2, -2);
                particlePose(bound, 2, -2);
                checkPoints(instance, 2, -2);
                require(instance.surface() == surface, "Unexpected output allocation");
                changed[12] = -3;
                var pose = ByteBuffer.allocateDirect(64).order(ByteOrder.nativeOrder());
                pose.asFloatBuffer().put(changed);
                try (var external = LumenGpu.getDevice().createBuffer(() -> "External pose",
                        LumenGpuBuffer.USAGE_STORAGE | LumenGpuBuffer.USAGE_COPY_DST, pose)) {
                    check(instance.update(external.slice()), -3, -2);
                    particlePose(bound, -3, -2);
                    checkPoints(instance, -3, -2);
                }
                changed[5] = Float.NaN;
                try {
                    instance.update(changed);
                    throw new AssertionError("Invalid pose accepted");
                } catch (IllegalArgumentException expected) {
                    check(instance.surface(), -3, -2);
                }
                try (var second = gpu.upload(asset)) {
                    check(second.surface(), 1, 1);
                }
            }
            require(!surface.vertices().buffer().isClosed(), "Buffer released before fence");
            backend.drainFencedTasks();
            require(surface.vertices().buffer().isClosed() && surface.indices().buffer().isClosed(), "Leaked surface");
            try {
                instance.surface();
                throw new AssertionError("Closed instance accepted");
            } catch (IllegalStateException expected) {
                instance.close();
            }
            require(GL45C.glGetError() == 0, "OpenGL shutdown error");
            System.out.println("PASS LFSK " + (pair.deform().openglGlsl() == null ? "SPIR-V" : "GLSL"));
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}
