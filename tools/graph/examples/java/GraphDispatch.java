import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderCapabilities;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;

/**
 * Host-side example for a v1 graph kernel compiled from a trusted project.
 * The caller owns the ComputeRuntime, the frame uniform and two state buffers.
 * Bind only the .comp and Vulkan .spv from the same validated compiler output.
 */
public final class GraphDispatch implements AutoCloseable {
    private final ComputeKernel kernel;
    private final int count;
    private final int steps;

    public GraphDispatch(ComputeRuntime runtime, String name, int count, int steps,
                         String glsl, byte[] vulkanSpirv) {
        if (count < 1 || count > 65536 || steps < 1 || steps > 8
                || 16L * count > runtime.maxStorageBufferBytes()
                || (count + 63) / 64 > runtime.maxWorkGroups(0))
            throw new IllegalArgumentException("Compute graph exceeds the device or graph limit");
        this.count = count;
        this.steps = steps;
        ShaderProgram shader = ShaderProgram.builder(name)
                .openglGlsl(glsl).vulkanSpirv(vulkanSpirv).vulkanEntryPoint("main")
                .workgroup(64, 1, 1)
                .capabilities(new ShaderCapabilities(false, false, false, true))
                .binding(new ShaderBinding.UniformBuffer("GraphFrame", 0, 0, 0))
                .binding(new ShaderBinding.StorageBuffer("GraphPrevious", ComputeAccess.READ_ONLY, 0, 1, 1))
                .binding(new ShaderBinding.StorageBuffer("GraphNext", ComputeAccess.WRITE_ONLY, 0, 2, 2))
                .build();
        kernel = runtime.createKernel(shader);
    }

    /**
     * Record on the normal render command stream, outside independent-dispatch batching.
     * Frame contains four floats (time, seconds per substep, seed, reserved).
     * The next frame must start from the returned slice and write to the other one.
     */
    public LumenGpuBufferSlice update(LumenGpuBufferSlice frame, LumenGpuBufferSlice previous,
                                      LumenGpuBufferSlice next) {
        if (frame.length() < 16 || previous.length() != count * 16L || next.length() != count * 16L
                || previous.buffer() == next.buffer() || previous.buffer() == frame.buffer()
                || next.buffer() == frame.buffer())
            throw new IllegalArgumentException("Provide a frame and two separate state buffers");
        for (int step = 0; step < steps; step++) {
            var bindings = ComputeBindings.builder()
                    .uniform("GraphFrame", frame)
                    .storage("GraphPrevious", previous, ComputeAccess.READ_ONLY)
                    .storage("GraphNext", next, ComputeAccess.WRITE_ONLY)
                    .build();
            kernel.dispatch(bindings, count, 1, 1);
            LumenGpuBufferSlice swap = previous;
            previous = next;
            next = swap;
        }
        return previous;
    }

    @Override public void close() { kernel.close(); }
}
