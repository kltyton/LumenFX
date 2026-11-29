package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.IntBuffer;
import java.util.function.Supplier;
import org.lwjgl.PointerBuffer;

/** Backend-agnostic scoped graphics render pass. */
public interface LumenRenderPass extends AutoCloseable {
    int MAX_VERTEX_BUFFERS = 8;

    record RenderArea(int x, int y, int width, int height) {
        public boolean fillsTexture(LumenGpuTextureView view) {
            return x == 0 && y == 0 && width == view.getWidth(0) && height == view.getHeight(0);
        }
    }

    default void pushDebugGroup(Supplier<String> label) { }
    default void popDebugGroup() { }

    void setPipeline(LumenRenderPipeline pipeline);
    void bindTexture(String name, LumenGpuTextureView view, LumenGpuSampler sampler);
    void setUniform(String name, LumenGpuBuffer buffer);
    void setUniform(String name, LumenGpuBufferSlice slice);
    void enableScissor(int x, int y, int width, int height);
    void disableScissor();
    void setVertexBuffer(int slot, LumenGpuBufferSlice slice);
    void setIndexBuffer(LumenGpuBuffer buffer, LumenIndexType indexType);

    void draw(int firstVertex, int vertexCount, int firstInstance, int instanceCount);
    void drawIndexed(int baseVertex, int firstIndex, int indexCount, int firstInstance, int instanceCount);
    void drawIndirect(LumenGpuBufferSlice indirectArgs, int drawCount);
    void drawIndexedIndirect(LumenGpuBufferSlice indirectArgs, int drawCount);

    default void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
        for (int i = 0; i < drawCount; i++) {
            draw(firstVertices.get(i), vertexCounts.get(i), 0, 1);
        }
    }

    default void multiDrawIndexed(PointerBuffer indexByteOffsets, IntBuffer indexCounts, IntBuffer baseVertices, int drawCount) {
        // Default fallback overridden by backends that support glMultiDrawElementsBaseVertex natively.
        throw new UnsupportedOperationException("multiDrawIndexed requires backend support");
    }

    /** Underlying backend RenderPass for backend-specific hooks. */
    default Object nativeHandle() { return this; }

    @Override
    void close();
}
