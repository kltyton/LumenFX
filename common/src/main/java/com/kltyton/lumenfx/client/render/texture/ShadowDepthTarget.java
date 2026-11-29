package com.kltyton.lumenfx.client.render.texture;

import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.function.Supplier;

/** Renderable depth surfaces and their sampled image share a single allocation. */
public interface ShadowDepthTarget extends AutoCloseable {
    int size();
    int viewCount();
    LumenGpuTextureView rasterColorView();
    LumenGpuTextureView sampled();
    LumenGpuTextureView face(int index);
    LumenRenderPassDescriptor descriptor(int index, double clearDepth);
    LumenRenderPassDescriptor descriptor(int index, Supplier<String> label);
    void copyFrom(ShadowDepthTarget source);
    @Override void close();
}
