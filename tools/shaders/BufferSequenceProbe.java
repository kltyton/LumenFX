import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.GlComputeKernel.BufferSequence;
import com.kltyton.lumenfx.client.render.compute.GlKernelPrewarm;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import java.lang.reflect.Proxy;
import java.util.List;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import org.lwjgl.opengl.GL;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL43C.*;

/** Standalone hidden GL context. Run as its own process with the development classpath. */
public final class BufferSequenceProbe {
    private record Buffer(int glHandle) implements LumenGpuBuffer {
        public long size() { return 65536L; }
        public int usage() { return USAGE_STORAGE | USAGE_UNIFORM | USAGE_COPY_SRC; }
        public boolean isClosed() { return false; }
        public LumenGpuBufferSlice.MappedView map(long offset, long length, boolean read, boolean write) {
            throw new UnsupportedOperationException();
        }
        public void close() { glDeleteBuffers(glHandle); }
    }

    private static Buffer buffer() {
        var b = new Buffer(glGenBuffers());
        glBindBuffer(GL_COPY_WRITE_BUFFER, b.glHandle());
        glBufferData(GL_COPY_WRITE_BUFFER, b.size(), GL_DYNAMIC_COPY);
        return b;
    }

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }

    private static ShaderProgram program(int slot, int factor) {
        return ShaderProgram.builder("dependent" + slot)
                .openglGlsl("""
                        #version 430 core
                        layout(local_size_x=1) in;
                        layout(std140, binding=0) uniform Params { uint delta; };
                        layout(std430, binding=%d) buffer Values { uint x; };
                        void main(){ x = x * %du + delta; }
                        """.formatted(slot, factor))
                .binding(new ShaderBinding.UniformBuffer("Params", 0, 0, 0))
                .binding(new ShaderBinding.StorageBuffer("Values", ComputeAccess.READ_WRITE, 0, 1, slot))
                .build();
    }

    private static void verify(Buffer host, Buffer other, int original) {
        require(glGetInteger(GL_CURRENT_PROGRAM) == original, "program");
        require(glGetInteger(GL_ACTIVE_TEXTURE) == GL_TEXTURE5, "active texture");
        require(glGetInteger(GL_UNIFORM_BUFFER_BINDING) == other.glHandle(), "generic UBO");
        require(glGetInteger(GL_SHADER_STORAGE_BUFFER_BINDING) == other.glHandle(), "generic SSBO");
        require(glGetIntegeri(GL_UNIFORM_BUFFER_BINDING, 0) == host.glHandle(), "UBO");
        require(glGetInteger64i(GL_UNIFORM_BUFFER_START, 0) == 256, "UBO range");
        for (int i : new int[]{0, 2}) {
            require(glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, i) == host.glHandle(), "SSBO");
            require(glGetInteger64i(GL_SHADER_STORAGE_BUFFER_START, i) == 512 + i * 256, "SSBO offset");
            require(glGetInteger64i(GL_SHADER_STORAGE_BUFFER_SIZE, i) == 64, "SSBO size");
        }
        require(glGetError() == GL_NO_ERROR, "GL error");
    }

    private static void run(ComputeKernel first, ComputeKernel second) {
        try (first; second; var host = buffer(); var other = buffer(); var data = buffer()) {
            glBufferSubData(GL_COPY_WRITE_BUFFER, 0L, new int[]{1});
            glBufferSubData(GL_COPY_WRITE_BUFFER, 256L, new int[]{3});
            glBindBufferRange(GL_UNIFORM_BUFFER, 0, host.glHandle(), 256, 16);
            for (int i : new int[]{0, 2}) glBindBufferRange(GL_SHADER_STORAGE_BUFFER, i, host.glHandle(), 512 + i * 256, 64);
            glBindBuffer(GL_UNIFORM_BUFFER, other.glHandle());
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, other.glHandle());
            glActiveTexture(GL_TEXTURE5);
            int original = glGetInteger(GL_CURRENT_PROGRAM);
            var inputs = ComputeBindings.builder().uniform("Params", data.slice(256, 16))
                    .storage("Values", data.slice(0, 4), ComputeAccess.READ_WRITE).build();
            var commands = new BufferSequence(first);
            try (commands) {
                commands.dispatch(first, inputs, 1);
                commands.dispatch(second, inputs, 1);
                commands.dispatch(first, inputs, 1);
                require(glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 2) == data.glHandle(), "early restore");
                require(glGetIntegeri(GL_SHADER_STORAGE_BUFFER_BINDING, 0) == host.glHandle(), "sparse layout");
            }
            verify(host, other, original);
            int[] value = new int[1];
            glGetBufferSubData(GL_COPY_WRITE_BUFFER, 0, value);
            require(value[0] == ((1 * 2 + 3) * 5 + 3) * 2 + 3, "dependency order");
            try {
                commands.dispatch(first, inputs, 1);
                throw new AssertionError("closed sequence accepted");
            } catch (IllegalStateException expected) {
                require(expected.getMessage().contains("closed"), "closed diagnostic");
            }
            try (var more = new BufferSequence(first)) {
                more.dispatch(first, inputs, 1);
                more.dispatch(second, ComputeBindings.builder().uniform("Params", data.slice(256, 16)).build(), 1);
                throw new AssertionError("missing binding accepted");
            } catch (IllegalArgumentException expected) {
                require(expected.getMessage().contains("Values"), "binding diagnostic");
            }
            verify(host, other, original);
            System.out.println("PASS dependent writes, sparse fallback, host ranges, exceptions and close");
        }
    }

    public static void main(String[] args) throws Exception {
        require(glfwInit(), "GLFW");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_FOCUSED, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 6);
        long window = glfwCreateWindow(48, 48, "buffer sequence", 0, 0);
        try {
            require(window != 0, "OpenGL 4.6");
            glfwMakeContextCurrent(window);
            GL.createCapabilities();
            System.out.println(glGetString(GL_RENDERER));
            Thread owner = Thread.currentThread();
            LumenGpu.install((LumenGpu.Backend) Proxy.newProxyInstance(BufferSequenceProbe.class.getClassLoader(),
                    new Class<?>[]{LumenGpu.Backend.class}, (proxy, method, params) -> {
                        require(Thread.currentThread() == owner, "off-thread context");
                        switch (method.getName()) {
                            case "assertOnRenderThread" -> { }
                            case "queueFencedTask" -> ((Runnable) params[0]).run();
                            default -> throw new UnsupportedOperationException(method.getName());
                        }
                        return null;
                    }));
            var first = program(2, 2);
            var second = program(0, 5);
            var queue = new LinkedBlockingQueue<Runnable>();
            var result = GlKernelPrewarm.run(List.of(first, second), queue::add,
                    ready -> run(ready.take(first), ready.take(second)));
            while (!result.isDone()) {
                var next = queue.poll(10, TimeUnit.SECONDS);
                require(next != null, "render queue starved");
                next.run();
            }
            result.join();
        } finally {
            if (window != 0) glfwDestroyWindow(window);
            glfwTerminate();
        }
    }
}
