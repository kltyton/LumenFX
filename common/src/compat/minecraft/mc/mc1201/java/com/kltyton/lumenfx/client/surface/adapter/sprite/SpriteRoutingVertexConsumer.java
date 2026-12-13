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

    @Override public VertexConsumer vertex(double x, double y, double z) { return delegate.vertex(x, y, z); }
    @Override public VertexConsumer color(int r, int g, int b, int a) { return delegate.color(r, g, b, a); }
    @Override public VertexConsumer uv(float u, float v) { return delegate.uv(u, v); }
    @Override public VertexConsumer overlayCoords(int u, int v) { return delegate.overlayCoords(u, v); }
    @Override public VertexConsumer uv2(int u, int v) { return delegate.uv2(u, v); }
    @Override public VertexConsumer normal(float x, float y, float z) { return delegate.normal(x, y, z); }
    @Override public void endVertex() { delegate.endVertex(); }
    @Override public void vertex(float x, float y, float z, float r, float g, float b, float a,
            float u, float v, int overlay, int light, float nx, float ny, float nz) {
        delegate.vertex(x, y, z, r, g, b, a, u, v, overlay, light, nx, ny, nz);
    }
    @Override public void defaultColor(int r, int g, int b, int a) { delegate.defaultColor(r, g, b, a); }
    @Override public void unsetDefaultColor() { delegate.unsetDefaultColor(); }
}
