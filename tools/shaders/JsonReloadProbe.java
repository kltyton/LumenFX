import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.render.gpu.json.JsonGpuSimulationEngine;
import com.kltyton.lumenfx.client.resource.EffectJson;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.lang.reflect.Proxy;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import org.lwjgl.opengl.GL;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL43C.*;

/** Offscreen reload using real JSON kernels and a minimal device. Takes one GPU cloth effect. */
public final class JsonReloadProbe {
    private record Allocation(int glHandle, int usage, long size) implements LumenGpuBuffer {
        public boolean isClosed() { return false; }
        public LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            throw new UnsupportedOperationException();
        }
        public void close() { glDeleteBuffers(glHandle); }
    }

    private static void require(boolean test, String name) {
        if (!test) throw new AssertionError(name);
    }

    private static void install(Thread owner) {
        var device = (LumenGpuDevice) Proxy.newProxyInstance(JsonReloadProbe.class.getClassLoader(),
                new Class<?>[]{LumenGpuDevice.class}, (proxy, method, params) -> {
                    require(Thread.currentThread() == owner, "GPU on worker");
                    return switch (method.getName()) {
                        case "isOpenGl" -> true;
                        case "isVulkan" -> false;
                        case "createBuffer" -> {
                            int id = glGenBuffers();
                            glBindBuffer(GL_COPY_WRITE_BUFFER, id);
                            glBufferData(GL_COPY_WRITE_BUFFER, (long) params[2], GL_DYNAMIC_COPY);
                            yield new Allocation(id, (int) params[1], (long) params[2]);
                        }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                });
        LumenGpu.install((LumenGpu.Backend) Proxy.newProxyInstance(JsonReloadProbe.class.getClassLoader(),
                new Class<?>[]{LumenGpu.Backend.class}, (proxy, method, params) -> {
                    require(Thread.currentThread() == owner, "backend on worker");
                    return switch (method.getName()) {
                        case "assertOnRenderThread" -> null;
                        case "isOnRenderThread" -> true;
                        case "getDevice", "tryGetDevice" -> device;
                        case "queueFencedTask" -> { ((Runnable) params[0]).run(); yield null; }
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                }));
    }

    public static void main(String[] args) throws Exception {
        require(glfwInit(), "GLFW");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_FOCUSED, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 6);
        long window = glfwCreateWindow(48, 48, "JSON reload", 0, 0);
        try {
            require(window != 0, "OpenGL 4.6");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(glGetString(GL_RENDERER));
            var owner = Thread.currentThread();
            install(owner);
            var effect = EffectJson.read(JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject());
            var effects = List.of(effect, effect);
            var queue = new LinkedBlockingQueue<Runnable>();
            var count = new AtomicInteger();
            try (var workers = Executors.newFixedThreadPool(2); var engine = new JsonGpuSimulationEngine()) {
                Executor background = job -> workers.execute(() -> {
                    require(Thread.currentThread() != owner, "compile on render thread");
                    count.incrementAndGet();
                    job.run();
                });
                require(engine.prewarm(), "base kernels");
                var stale = engine.prewarmReloadKernels(effects, queue::add, background);
                engine.close();
                require(engine.prewarm(), "new generation");
                var old = queue.poll(30, TimeUnit.SECONDS);
                require(old != null, "old generation timed out");
                old.run();
                require(stale.isDone() && queue.isEmpty() && count.get() == 2, "stale generation");
                stale.join();
                var current = engine.prewarmReloadKernels(effects, queue::add, background);
                int slices = 0;
                long longest = 0;
                while (!current.isDone()) {
                    var next = queue.poll(30, TimeUnit.SECONDS);
                    require(next != null, "render queue starved");
                    long start = System.nanoTime();
                    next.run();
                    longest = Math.max(longest, System.nanoTime() - start);
                    slices++;
                }
                current.join();
                require(engine.prewarmReloadKernels(effects, queue::add,
                        job -> { throw new AssertionError("already linked"); }).isDone(), "repeat");
                require(count.get() == 4 && queue.isEmpty() && glGetError() == GL_NO_ERROR, "jobs or GL");
                System.out.println("PASS stale generation, worker compilation, stage deduplication, live kernels "
                        + "slices=" + slices + " longest_ns=" + longest);
            }
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
