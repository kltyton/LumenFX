// SPDX-License-Identifier: GPL-3.0-or-later
package example;

import com.kltyton.lumenfx.api.client.geometry.ParticleSurface;
import com.kltyton.lumenfx.client.render.gpu.skinning.GpuSkinning;
import com.kltyton.lumenfx.effect.asset.mesh.StaticMeshGeometryLoader;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.zip.ZipFile;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL45C;

/** Standalone DirectGL regression for tests/skin.py. GPU readbacks occur only in this test. */
public final class BlenderSkinCheck {
    private static void check(boolean ok) {
        if (!ok) throw new AssertionError();
    }

    private static byte[] bytes(ZipFile zip, String name) throws IOException {
        try (var input = zip.getInputStream(zip.getEntry("assets/qa/lumenfx/" + name))) {
            return input.readAllBytes();
        }
    }

    private static void reject(byte[] poses, byte[] skin, byte[] mesh) throws IOException {
        try {
            BlenderPoseClip.read(new ByteArrayInputStream(poses), skin, mesh);
            throw new AssertionError("Invalid clip accepted");
        } catch (IOException expected) {
            System.out.println("Rejected " + expected.getMessage());
        }
    }

    public static void main(String[] args) throws Exception {
        Path dir = Path.of(args[0]);
        var reference = ByteBuffer.wrap(Files.readAllBytes(dir.resolve("expected.bin")))
                .order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer();
        BlenderPoseClip clip;
        byte[] mesh;
        try (var zip = new ZipFile(dir.resolve("arm.zip").toFile())) {
            mesh = bytes(zip, "meshes/arm.lfmesh");
            var skin = bytes(zip, "skins/arm.lfskin");
            var poses = bytes(zip, "skins/arm.lfpose");
            clip = BlenderPoseClip.read(new ByteArrayInputStream(poses), skin, mesh);
            reject(Arrays.copyOf(poses, poses.length - 1), skin, mesh);
            reject(Arrays.copyOf(poses, poses.length + 1), skin, mesh);
            reject(poses, mesh, skin);
            reject(poses, skin, skin);
            ByteBuffer.wrap(poses).order(ByteOrder.LITTLE_ENDIAN).putFloat(poses.length - 4, Float.NaN);
            reject(poses, skin, mesh);
        }
        var rest = StaticMeshGeometryLoader.load(mesh, Identifier.parse("qa:arm"));
        check(clip.sampleCount() == 5 && clip.asset().vertexCount() == 8 && clip.asset().jointCount() == 2);
        check(rest.sections().size() == 2 && rest.textureCoordinateCount() == 1 && rest.indexCount() == 12);
        check(rest.color(0, 0) == 0 && rest.color(0, 1) > .2f && rest.color(0, 1) < .3f);
        var source = ParticleSurface.builder().mesh(rest, 1, key -> true).build();
        float[] packed = new float[source.storageFloats()];
        source.copyTo(packed, 0);
        var bytes = ByteBuffer.allocateDirect(packed.length * 4).order(ByteOrder.nativeOrder());
        bytes.asFloatBuffer().put(packed);
        GpuSkinning.precompile();
        check(GLFW.glfwInit());
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        long window = GLFW.glfwCreateWindow(1, 1, "Blender pose", 0, 0);
        check(window != 0);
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
            try (var gpu = GpuSkinning.open();
                 var resident = clip.upload();
                 var instance = gpu.upload(clip.asset());
                 var streamed = gpu.upload(clip.asset());
                 var buffer = LumenGpu.getDevice().createBuffer(() -> "Particle source",
                         LumenGpuBuffer.USAGE_STORAGE | LumenGpuBuffer.USAGE_COPY_DST, bytes)) {
                var bound = source.withSkin(instance);
                for (int n = 0; n < clip.sampleCount(); n++) {
                    double time = n * clip.stepSeconds();
                    var result = resident.update(instance, time);
                    float[] data = new float[8 * rest.vertexCount()];
                    GL45C.glGetNamedBufferSubData(result.vertices().buffer().glHandle(), 0, data);
                    var streaming = clip.update(streamed, time);
                    float[] compare = new float[data.length];
                    GL45C.glGetNamedBufferSubData(streaming.vertices().buffer().glHandle(), 0, compare);
                    check(Arrays.equals(data, compare));
                    float error = 0;
                    for (int i = 0; i < rest.vertexCount(); i++)
                        for (int d = 0; d < 3; d++)
                            error = Math.max(error, Math.abs(data[8 * i + d] - reference.get()));
                    System.out.println("Frame " + (n + 1) + " max error " + error);
                    check(error < 1e-5);
                    bound.applyPose(buffer, 0);
                    float[] output = new float[packed.length];
                    GL45C.glGetNamedBufferSubData(buffer.glHandle(), 0, output);
                    for (int i = 0; i < rest.indexCount(); i++)
                        System.arraycopy(data, rest.index(i) * 8, packed, 8 + 28 * (i / 3) + 8 * (i % 3), 3);
                    check(Arrays.equals(output, packed));
                }
            }
            backend.drainFencedTasks();
            check(!reference.hasRemaining() && GL45C.glGetError() == 0);
            System.out.println("PASS Blender -> LFSK -> resident/streaming GPU -> ParticleSurface, all poses, UV/color unchanged");
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}
