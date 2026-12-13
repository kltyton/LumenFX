package com.kltyton.lumenfx.client.surface.adapter.sprite;

import com.mojang.blaze3d.vertex.VertexConsumer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.OutlineBufferSource;
import net.minecraft.client.renderer.SubmitNodeStorage;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.resources.model.geometry.BakedQuad;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;

/** Per-submit buffer access used while 26.1.2 emits a block part's individual atlas quads. */
public final class NativeBlockSpriteRenderContext {
    private static final ThreadLocal<Frame> CURRENT = new ThreadLocal<>();
    private NativeBlockSpriteRenderContext() { }

    public static void push(SubmitNodeStorage.BlockModelSubmit submit,
            MultiBufferSource.BufferSource buffers, OutlineBufferSource outlines) {
        CURRENT.set(new Frame(submit, buffers, outlines, CURRENT.get()));
    }

    public static void pop() {
        Frame frame = CURRENT.get();
        if (frame == null || frame.previous == null) CURRENT.remove();
        else CURRENT.set(frame.previous);
    }

    public static VertexConsumer route(BakedQuad quad, VertexConsumer original, boolean outline) {
        Frame frame = CURRENT.get();
        if (frame == null || quad == null) return original;
        TextureAtlasSprite sprite = quad.materialInfo().sprite();
        RenderType routed = NativeSpriteSurfaceContext.renderTypeFor(frame.submit, frame.submit.renderType(), sprite);
        if (routed == frame.submit.renderType()) return original;
        return outline ? frame.outlines.getBuffer(routed) : frame.buffers.getBuffer(routed);
    }

    private static final class Frame {
        final SubmitNodeStorage.BlockModelSubmit submit;
        final MultiBufferSource.BufferSource buffers;
        final OutlineBufferSource outlines;
        final Frame previous;
        Frame(SubmitNodeStorage.BlockModelSubmit submit, MultiBufferSource.BufferSource buffers,
                OutlineBufferSource outlines, Frame previous) {
            this.submit = submit;
            this.buffers = buffers;
            this.outlines = outlines;
            this.previous = previous;
        }
    }
}
