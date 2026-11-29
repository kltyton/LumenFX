package com.kltyton.lumenfx.client.render.texture;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.OptionalDouble;
import java.util.function.Supplier;

/** One projected depth image serves both shadow raster and receiver sampling. */
public final class ProjectedShadowDepthTarget implements ShadowDepthTarget {
    private final int size;
    private final LumenGpuTexture depth;
    private final LumenGpuTextureView view;
    private final OwnedColorTarget rasterColor;

    public static int maximumSize() {
        var limits = LumenGpu.getDevice().getDeviceInfo().limits();
        int allocation = (int)Math.sqrt((double)limits.maxMemoryAllocationSize() / LumenGpuFormat.D32_FLOAT.blockSize());
        return Math.min(limits.maxTextureSize(), allocation);
    }

    public ProjectedShadowDepthTarget(String label, int size) {
        LumenGpu.assertOnRenderThread();
        if (size <= 0) throw new IllegalArgumentException("Projected shadow depth size must be positive");
        this.size = size;
        var device = LumenGpu.getDevice();
        depth = device.createTexture(label, LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING
                | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST, LumenGpuFormat.D32_FLOAT, size, size, 1, 1);
        LumenGpuTextureView next = null;
        try {
            next = device.createTextureView(depth);
            rasterColor = new OwnedColorTarget(label + " raster color slot", size, size, LumenGpuFormat.R8_UNORM);
        } catch (RuntimeException | Error failure) {
            if (next != null) next.close();
            depth.close();
            throw failure;
        }
        view = next;
    }

    @Override public int size() { return size; }
    @Override public int viewCount() { return 1; }
    @Override public LumenGpuTextureView rasterColorView() { return rasterColor.getColorTextureView(); }
    @Override public LumenGpuTextureView sampled() { return view; }
    @Override public LumenGpuTextureView face(int index) {
        if (index != 0) throw new IndexOutOfBoundsException(index);
        return view;
    }
    @Override public LumenRenderPassDescriptor descriptor(int index, double clearDepth) {
        return descriptor(index, OptionalDouble.of(clearDepth), () -> "LumenFX projected shadow depth");
    }
    @Override public LumenRenderPassDescriptor descriptor(int index, Supplier<String> label) {
        return descriptor(index, OptionalDouble.empty(), label);
    }
    private LumenRenderPassDescriptor descriptor(int index, OptionalDouble clearDepth, Supplier<String> label) {
        return LumenRenderPassDescriptor.create(label).withColorAttachment(rasterColorView())
                .withDepthAttachment(face(index), clearDepth).withRenderArea(new LumenRenderPass.RenderArea(0, 0, size, size));
    }
    @Override public void copyFrom(ShadowDepthTarget source) {
        if (!(source instanceof ProjectedShadowDepthTarget projected) || projected.size != size)
            throw new IllegalArgumentException("Projected shadow depth copy requires matching images");
        if (source != this)
            LumenGpu.getDevice().createCommandEncoder().copyTextureToTexture(projected.depth, depth, 0, 0, 0, 0, 0, size, size);
    }
    @Override public void close() {
        view.close();
        depth.close();
        rasterColor.close();
    }
}
