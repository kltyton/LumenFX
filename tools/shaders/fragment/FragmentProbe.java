package example;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture;
import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Part;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.GpuFragments;
import com.kltyton.lumenfx.api.client.fragment.GpuFragments.Kick;
import com.kltyton.lumenfx.api.client.fragment.GpuFragments.Settings;
import com.kltyton.lumenfx.client.render.gpu.fragment.FragmentKernels;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.gl.DirectGlLumenGpuBackend;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.Executors;
import javax.imageio.ImageIO;
import net.minecraft.resources.Identifier;
import org.joml.Vector4f;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL45C;

/** Standalone GL integration check. All device readbacks and PNG writes are limited to this probe. */
public final class FragmentProbe {
    private static final float DT = 1f / 120;
    private static final int W = 960, H = 600;

    private static void require(boolean value, String text) {
        if (!value) throw new AssertionError(text);
    }

    private static float[] read(LumenGpuBufferSlice buffer) {
        float[] values = new float[Math.toIntExact(buffer.length()/4)];
        GL45C.glGetNamedBufferSubData(buffer.buffer().glHandle(), buffer.offset(), values);
        for (float v : values) require(Float.isFinite(v), "Non-finite GPU result");
        return values;
    }

    private static void dump(ByteBuffer bytes, Path path) throws IOException {
        if (bytes.hasRemaining()) {
            byte[] copy = new byte[bytes.remaining()];
            bytes.duplicate().get(copy);
            Files.write(path, copy);
        }
    }

    private static int render(GpuFragments.Instance instance, LumenRenderTarget target, Path path) throws Exception {
        var draw = instance.prepareDraw();
        var commands = LumenGpu.getDevice().createCommandEncoder();
        try (var pass = commands.createRenderPass(() -> "Fragment probe", target.getColorTextureView(),
                Optional.of(new Vector4f(.036f, .065f, .11f, 1)), target.getDepthTextureView(), OptionalDouble.of(1))) {
            pass.setPipeline(CeramicPanel.PIPELINE);
            draw.submit(pass);
        }
        commands.submit();
        var pixels = ByteBuffer.allocateDirect(W*H*4);
        GL45C.glGetTextureImage(target.getColorTexture().glHandle(), 0, GL45C.GL_RGBA, GL45C.GL_UNSIGNED_BYTE, pixels);
        int filled = 0;
        var image = new BufferedImage(W,H,BufferedImage.TYPE_INT_RGB);
        for (int y=0; y<H; y++) for (int x=0; x<W; x++) {
            int offset = (y*W+x)*4;
            int rgb = pixels.getInt(offset) >>> 8;
            if (rgb != pixels.getInt(0) >>> 8) filled++;
            image.setRGB(x, H-1-y, rgb);
        }
        ImageIO.write(image, "png", path.toFile());
        require(filled > 12000, "Missing draw " + filled);
        return filled;
    }

    private static void dynamics(GpuFragments gpu) {
        var cube = ConvexSolid.box(new Point(-.5,1,-.5), new Point(.5,2,.5), 1, 0);
        var data = ConvexFracture.prefractured(List.of(new Part(cube, false)));
        var pin = new Settings(9.81f, 0, .15f, .7f, .4f, .5f, 10);
        try (var sim = gpu.upload(data, pin, List.of())) {
            var initial = read(sim.poses());
            sim.advance(DT, new Kick(cube.center(), 5, new Point(.2,0,0), 0));
            require(Arrays.equals(initial, read(sim.poses())), "Pin broke below threshold");
            sim.advance(DT, new Kick(cube.center(), 5, new Point(0,-1,0), 0));
            for (int i=0; i<300; i++) sim.advance(DT, Kick.NONE);
            var pose = read(sim.poses());
            require(Math.abs(pose[1]-.5f) < 1e-5 && pose[3] >= .45f, "Floor sleep " + Arrays.toString(pose));
            sim.advance(DT, new Kick(new Point(.35,.5,0), 2, new Point(0,2,0), 0));
            pose = read(sim.poses());
            require(pose[1] > .5f && pose[3] == 0 && Math.abs(pose[14]) > .2f, "Impulse angular response");
            sim.reassemble(.5f);
            float mid = read(sim.poses())[1];
            require(mid > pose[1] && mid < initial[1], "Reassembly progress");
            sim.reassemble(1);
            require(Arrays.equals(initial, read(sim.poses())), "Reassembly reset");
        }
        var obstacle = new GpuFragments.Box(new Point(-2,-.8,-2), new Point(2,.8,2));
        try (var sim = gpu.upload(data, Settings.DEFAULT, List.of(obstacle))) {
            for (int i = 0; i < 300; ++i) sim.advance(DT, Kick.NONE);
            var pose = read(sim.poses());
            require(Math.abs(pose[1] - 1.3f) < 1e-5, "Box support " + Arrays.toString(pose));
        }
        try (var sim = gpu.upload(data,new Settings(10,0,0,0,0,0,DT),List.of())) {
            require(!sim.advance(DT, Kick.NONE), "Lifetime did not recycle");
            try { sim.prepareDraw(); throw new AssertionError("Use after close"); }
            catch (IllegalStateException expected) { require(gpu.reservedBytes()==0, "Budget leak"); }
        }
        System.out.println("PASS break threshold, support plane, sleep, wake, torque, obstacle, assembly, expiry");
    }

    public static void main(String[] args) throws Exception {
        Path pack = Path.of(args[0]), out = Path.of(args[1]);
        var worker = Executors.newFixedThreadPool(2);
        var prepared = CeramicPanel.prepare(worker);
        worker.shutdown();
        var data = prepared.get();
        GpuFragments.precompile();
        var kernels = FragmentKernels.compile();
        for (var p : List.of(kernels.step(), kernels.transform())) {
            dump(p.vulkanSpirv(), out.resolve(p.name()+".vk.spv"));
            dump(p.openglSpirv(), out.resolve(p.name()+".gl.spv"));
        }
        require(GLFW.glfwInit(), "GLFW");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        long window = GLFW.glfwCreateWindow(2,2,"Fragment probe",0,0);
        require(window != 0, "Context");
        try {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(GL45C.glGetString(GL45C.GL_RENDERER) + " " + GL45C.glGetString(GL45C.GL_VERSION));
            var thread = Thread.currentThread();
            var backend = new DirectGlLumenGpuBackend(new DirectGlLumenGpuBackend.HostHooks() {
                public boolean isOnRenderThread() { return Thread.currentThread() == thread; }
                public String loadTextResource(Identifier id) {
                    Path file = pack.resolve("assets").resolve(id.getNamespace()).resolve(id.getPath());
                    try { return Files.isRegularFile(file) ? Files.readString(file) : null; }
                    catch (IOException e) { throw new UncheckedIOException(e); }
                }
                public LumenRenderTarget wrapMainRenderTarget() { throw new UnsupportedOperationException(); }
            });
            LumenGpu.install(backend);
            require(LumenGpu.getDevice().precompilePipeline(CeramicPanel.PIPELINE).isValid(), "Invalid render pipeline");
            try (var gpu = GpuFragments.open()) {
                dynamics(gpu);
                require(gpu.pendingReleaseBytes() > 0, "Missing fenced resource reservation");
                backend.drainFencedTasks();
                require(gpu.pendingReleaseBytes() == 0, "Retired buffers still charged");
                try (var target = LumenGpu.getDevice().createTextureTarget("Fragment probe",W,H,true);
                     var sim = CeramicPanel.install(gpu,data)) {
                    float[] rest = read(sim.prepareDraw().vertices());
                    int start = render(sim,target,out.resolve("panel.png"));
                    sim.advance(DT, CeramicPanel.IMPULSE);
                    for (int i = 0; i < 23; i++) sim.advance(DT, Kick.NONE);
                    int broken = render(sim,target,out.resolve("broken.png"));
                    var changed = read(sim.prepareDraw().vertices());
                    require(!Arrays.equals(rest, changed), "No movement");
                    for (int i = 0; i < rest.length; i+=12) {
                        int id = (int)rest[i+3];
                        for (int c = 0; c < 12; c++) if (data.parts().get(id).fixed() || c==3 || c>=7)
                            require(rest[i+c] == changed[i+c], "Pinned or metadata drift");
                    }
                    for (int i=0; i<240; i++) sim.advance(DT,Kick.NONE);
                    var fallen = read(sim.prepareDraw().vertices());
                    for (int i=1; i<fallen.length; i+=12) require(fallen[i] >= -1e-4, "Floor penetration");
                    int end = render(sim,target,out.resolve("fallen.png"));
                    sim.reassemble(1);
                    require(Arrays.equals(rest,read(sim.prepareDraw().vertices())), "Panel reset");
                    System.out.printf("PASS %d bodies %d vertices %d device bytes, filled pixels %d/%d/%d%n",
                            data.parts().size(),data.vertexCount(),gpu.reservedBytes(),start,broken,end);
                }
                require(gpu.reservedBytes()==0, "Budget not released");
            }
            backend.drainFencedTasks();
            LumenGpu.getDevice().releasePipeline(CeramicPanel.PIPELINE);
            require(GL45C.glGetError()==0, "OpenGL error");
            System.out.println("PASS compute -> draw -> fenced close");
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}
