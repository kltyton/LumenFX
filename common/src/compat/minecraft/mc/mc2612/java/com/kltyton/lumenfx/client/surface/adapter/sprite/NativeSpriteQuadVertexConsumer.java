package com.kltyton.lumenfx.client.surface.adapter.sprite;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.QuadInstance;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.function.Function;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;

/** Delegates normal vertex calls while choosing the correct prepared builder for each baked quad. */
public final class NativeSpriteQuadVertexConsumer implements VertexConsumer {
    private final VertexConsumer delegate;
    private final Object submit;
    private final RenderType originalType;
    private final Function<RenderType, VertexConsumer> builder;

    public NativeSpriteQuadVertexConsumer(VertexConsumer delegate, Object submit, RenderType originalType,
            Function<RenderType, VertexConsumer> builder) {
        this.delegate = delegate;
        this.submit = submit;
        this.originalType = originalType;
        this.builder = builder;
    }

    private VertexConsumer forQuad(BakedQuad quad) {
        RenderType type = NativeSpriteSurfaceContext.renderTypeFor(
                this.submit, this.originalType, quad.materialInfo().sprite());
        return type == this.originalType ? this.delegate : this.builder.apply(type);
    }

    @Override public VertexConsumer addVertex(float x, float y, float z) { return this.delegate.addVertex(x, y, z); }
    @Override public VertexConsumer setColor(int r, int g, int b, int a) { return this.delegate.setColor(r, g, b, a); }
    @Override public VertexConsumer setColor(int color) { return this.delegate.setColor(color); }
    @Override public VertexConsumer setUv(float u, float v) { return this.delegate.setUv(u, v); }
    @Override public VertexConsumer setUv1(int u, int v) { return this.delegate.setUv1(u, v); }
    @Override public VertexConsumer setUv2(int u, int v) { return this.delegate.setUv2(u, v); }
    @Override public VertexConsumer setNormal(float x, float y, float z) { return this.delegate.setNormal(x, y, z); }
    @Override public VertexConsumer setLineWidth(float width) { return this.delegate.setLineWidth(width); }

    @Override public void putBakedQuad(PoseStack.Pose pose, BakedQuad quad, QuadInstance instance) {
        this.forQuad(quad).putBakedQuad(pose, quad, instance);
    }

    @Override public void putBlockBakedQuad(float x, float y, float z, BakedQuad quad, QuadInstance instance) {
        this.forQuad(quad).putBlockBakedQuad(x, y, z, quad, instance);
    }
}
