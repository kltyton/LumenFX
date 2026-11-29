package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.mojang.blaze3d.systems.RenderPass;
import java.nio.IntBuffer;
import java.util.function.Supplier;
import org.lwjgl.PointerBuffer;

/** Thin wrapper delegating {@link LumenRenderPass} calls directly to MC 26.2/26.3 RenderPass. */
public final class Blaze3dRenderPass implements LumenRenderPass {
    private final RenderPass delegate;

    public Blaze3dRenderPass(RenderPass delegate) {
        this.delegate = delegate;
    }

    @Override public void pushDebugGroup(Supplier<String> label) { delegate.pushDebugGroup(label); }
    @Override public void popDebugGroup() { delegate.popDebugGroup(); }

    @Override
    public void setPipeline(LumenRenderPipeline pipeline) {
        RenderPass pass = this.delegate;
        pass.setPipeline(Blaze3dConversions.toNative(pipeline));
    }

    @Override
    public void bindTexture(String name, LumenGpuTextureView view, LumenGpuSampler sampler) {
        delegate.bindTexture(name, Blaze3dConversions.toNative(view), Blaze3dConversions.toNative(sampler));
    }

    @Override
    public void setUniform(String name, LumenGpuBuffer buffer) {
        delegate.setUniform(name, Blaze3dConversions.toNative(buffer));
    }

    @Override
    public void setUniform(String name, LumenGpuBufferSlice slice) {
        delegate.setUniform(name, Blaze3dConversions.toNative(slice));
    }

    @Override public void enableScissor(int x, int y, int width, int height) { delegate.enableScissor(x, y, width, height); }
    @Override public void disableScissor() { delegate.disableScissor(); }

    @Override
    public void setVertexBuffer(int slot, LumenGpuBufferSlice slice) {
        delegate.setVertexBuffer(slot, Blaze3dConversions.toNative(slice));
    }

    @Override
    public void setIndexBuffer(LumenGpuBuffer buffer, LumenIndexType indexType) {
        delegate.setIndexBuffer(Blaze3dConversions.toNative(buffer), Blaze3dConversions.toNative(indexType));
    }

    @Override
    public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
        delegate.draw(vertexCount, instanceCount, firstVertex, firstInstance);
    }

    @Override
    public void drawIndexed(int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        delegate.drawIndexed(indexCount, instanceCount, firstIndex, baseVertex, firstInstance);
    }

    @Override
    public void drawIndirect(LumenGpuBufferSlice indirectArgs, int drawCount) {
        delegate.drawIndirect(Blaze3dConversions.toNative(indirectArgs), drawCount);
    }

    @Override
    public void drawIndexedIndirect(LumenGpuBufferSlice indirectArgs, int drawCount) {
        delegate.drawIndexedIndirect(Blaze3dConversions.toNative(indirectArgs), drawCount);
    }

    @Override
    public void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
        delegate.multiDraw(firstVertices, vertexCounts, drawCount);
    }

    @Override
    public void multiDrawIndexed(PointerBuffer indexByteOffsets, IntBuffer indexCounts, IntBuffer baseVertices, int drawCount) {
        delegate.multiDrawIndexed(indexByteOffsets, indexCounts, baseVertices, drawCount);
    }

    @Override public Object nativeHandle() { return delegate; }
    @Override public void close() { delegate.close(); }
}
