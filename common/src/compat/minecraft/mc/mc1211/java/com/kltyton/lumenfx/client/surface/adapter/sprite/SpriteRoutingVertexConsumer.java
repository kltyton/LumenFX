package com.kltyton.lumenfx.client.surface.adapter.sprite;

import com.kltyton.lumenfx.client.surface.adapter.EntitySurfaceRenderContext;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.block.model.BakedQuad;

/** Preserves the selected item RenderType and its foil/tint/light consumers while routing each quad. */
public final class SpriteRoutingVertexConsumer implements VertexConsumer {
    private final MultiBufferSource.BufferSource buffers;
    private final RenderType sourceType;
    private final VertexConsumer delegate;

    public SpriteRoutingVertexConsumer(MultiBufferSource.BufferSource buffers, RenderType sourceType,
            VertexConsumer delegate) {
        this.buffers = buffers;
        this.sourceType = sourceType;
        this.delegate = delegate;
    }

    public VertexConsumer forQuad(BakedQuad quad) {
        var entity = EntitySurfaceRenderContext.currentEntity();
        if (entity == null) return this;
        RenderType routed = LegacySpriteRenderTypeAdapter.route(entity, sourceType, quad.getSprite());
        return routed == sourceType ? this
                : new SpriteRoutingVertexConsumer(buffers, routed, buffers.getBuffer(routed));
    }

    @Override public VertexConsumer addVertex(float x, float y, float z) { return delegate.addVertex(x, y, z); }
    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return delegate.setColor(r, g, b, a); }
    @Override public VertexConsumer setUv(float u, float v) { return delegate.setUv(u, v); }
    @Override public VertexConsumer setUv1(int u, int v) { return delegate.setUv1(u, v); }
    @Override public VertexConsumer setUv2(int u, int v) { return delegate.setUv2(u, v); }
    @Override public VertexConsumer setNormal(float x, float y, float z) { return delegate.setNormal(x, y, z); }
    @Override public void addVertex(float x, float y, float z, int color, float u, float v,
            int overlay, int light, float nx, float ny, float nz) {
        delegate.addVertex(x, y, z, color, u, v, overlay, light, nx, ny, nz);
    }
}
