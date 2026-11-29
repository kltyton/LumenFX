package com.kltyton.lumenfx.client.render.fog;

import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ComputeBindings;
import com.kltyton.lumenfx.client.render.compute.ComputeKernel;
import com.kltyton.lumenfx.client.render.compute.ComputeRuntime;
import com.kltyton.lumenfx.client.render.compute.ComputeTexture;
import com.kltyton.lumenfx.client.resource.shader.PreparedFogIntegration;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;

/** Each XY invocation retains the original integration order while writing all depth slices. */
public final class FogIntegration implements AutoCloseable {
    private final ComputeRuntime runtime;
    private final ComputeKernel kernel;

    public FogIntegration(PreparedFogIntegration prepared) {
        LumenGpu.assertOnRenderThread();
        runtime = ComputeRuntime.create(LumenGpu.getDevice());
        try { kernel = runtime.createKernel(prepared.shader()); }
        catch (RuntimeException | Error error) { runtime.close(); throw error; }
    }

    ComputeTexture createOutput(FroxelGrid grid) {
        return runtime.createTexture2D("Fog.Integrated", LumenGpuFormat.RGBA16_FLOAT,
                grid.atlas().width(), grid.atlas().height(), 1);
    }

    LumenGpuTextureView integrate(LumenGpuTextureView scattering, LumenGpuBufferSlice uniforms, FroxelGrid grid, ComputeTexture output) {
        LumenGpu.assertOnRenderThread();
        var bindings = ComputeBindings.builder().uniform("FogVolume", uniforms)
                .texture("ScatteringSampler", scattering, LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR))
                .image("IntegratedOutput", output, ComputeAccess.WRITE_ONLY, 0, 0, 1).build();
        kernel.dispatch(bindings, grid.x(), grid.y());
        return output.sampledView();
    }

    @Override public void close() {
        LumenGpu.assertOnRenderThread();
        kernel.close();
        runtime.close();
    }
}
