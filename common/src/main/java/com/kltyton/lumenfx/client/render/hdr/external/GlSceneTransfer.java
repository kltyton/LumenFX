package com.kltyton.lumenfx.client.render.hdr.external;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL30C;

/**
 * Performs cross-format OpenGL framebuffer blits between external shaderpack textures
 * and LumenFX-owned attachments without taking ownership of host textures.
 */
public final class GlSceneTransfer implements AutoCloseable {
    private final int[] fboPair = new int[2]; // [0] = read FBO, [1] = draw FBO

    private record Surface(int glName, int glTarget, int width, int height) {
        void validate(String role) {
            if (glName <= 0) {
                throw new IllegalArgumentException("Invalid OpenGL texture handle for " + role + ": " + glName);
            }
            if (width <= 0 || height <= 0) {
                throw new IllegalArgumentException("Non-positive dimensions for " + role + ": " + width + "x" + height);
            }
        }
    }

    private static final class SavedGlBlitState implements AutoCloseable {
        private final int priorReadFbo;
        private final int priorDrawFbo;
        private final boolean priorScissor;
        private final boolean priorSrgb;
        private final int attachmentPoint;
        private final int srcTarget;
        private final int dstTarget;

        SavedGlBlitState(int attachmentPoint, int srcTarget, int dstTarget) {
            this.attachmentPoint = attachmentPoint;
            this.srcTarget = srcTarget;
            this.dstTarget = dstTarget;
            this.priorReadFbo = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
            this.priorDrawFbo = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
            this.priorScissor = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
            this.priorSrgb = GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB);
            if (priorScissor) GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            if (priorSrgb) GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
        }

        @Override
        public void close() {
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, attachmentPoint, srcTarget, 0, 0);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, attachmentPoint, dstTarget, 0, 0);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, priorReadFbo);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, priorDrawFbo);
            if (priorScissor) GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
            if (priorSrgb) GL11C.glEnable(GL30C.GL_FRAMEBUFFER_SRGB);
        }
    }

    public void importColor(int source, int width, int height, LumenGpuTexture destination) {
        importColor(source, GL11C.GL_TEXTURE_2D, width, height, destination, width, height);
    }

    public void importColor(int source, int sourceTarget, int sourceWidth, int sourceHeight,
                            LumenGpuTexture destination, int destinationWidth, int destinationHeight) {
        blitSurfaces(
                new Surface(source, sourceTarget, sourceWidth, sourceHeight),
                new Surface(destination.glHandle(), GL11C.GL_TEXTURE_2D, destinationWidth, destinationHeight),
                false);
    }

    public void exportColor(LumenGpuTexture source, int destination, int width, int height) {
        exportColor(source, width, height, destination, GL11C.GL_TEXTURE_2D, width, height);
    }

    public void exportColor(LumenGpuTexture source, int sourceWidth, int sourceHeight,
                            int destination, int destinationTarget, int destinationWidth, int destinationHeight) {
        blitSurfaces(
                new Surface(source.glHandle(), GL11C.GL_TEXTURE_2D, sourceWidth, sourceHeight),
                new Surface(destination, destinationTarget, destinationWidth, destinationHeight),
                false);
    }

    public void transferDepth(LumenGpuTexture source, int sourceWidth, int sourceHeight,
                              LumenGpuTexture destination, int destinationWidth, int destinationHeight) {
        blitSurfaces(
                new Surface(source.glHandle(), GL11C.GL_TEXTURE_2D, sourceWidth, sourceHeight),
                new Surface(destination.glHandle(), GL11C.GL_TEXTURE_2D, destinationWidth, destinationHeight),
                true);
    }

    private void blitSurfaces(Surface src, Surface dst, boolean depthOnly) {
        LumenGpu.assertOnRenderThread();
        src.validate("source");
        dst.validate("destination");
        if (src.glName() == dst.glName()) {
            throw new IllegalArgumentException("Source and destination textures must be distinct");
        }
        ensureFboPair();
        int attachment = depthOnly ? GL30C.GL_DEPTH_ATTACHMENT : GL30C.GL_COLOR_ATTACHMENT0;
        int bufferSelect = depthOnly ? GL11C.GL_NONE : GL30C.GL_COLOR_ATTACHMENT0;
        int bitMask = depthOnly ? GL11C.GL_DEPTH_BUFFER_BIT : GL11C.GL_COLOR_BUFFER_BIT;
        boolean scaled = src.width() != dst.width() || src.height() != dst.height();
        int filter = (!depthOnly && scaled) ? GL11C.GL_LINEAR : GL11C.GL_NEAREST;

        try (var ignored = new SavedGlBlitState(attachment, src.glTarget(), dst.glTarget())) {
            attachEndpoint(GL30C.GL_READ_FRAMEBUFFER, fboPair[0], attachment, src);
            GL11C.glReadBuffer(bufferSelect);
            attachEndpoint(GL30C.GL_DRAW_FRAMEBUFFER, fboPair[1], attachment, dst);
            GL11C.glDrawBuffer(bufferSelect);
            GL30C.glBlitFramebuffer(
                    0, 0, src.width(), src.height(),
                    0, 0, dst.width(), dst.height(),
                    bitMask, filter);
        }
    }

    private void ensureFboPair() {
        if (fboPair[0] == 0) {
            fboPair[0] = GL30C.glGenFramebuffers();
            fboPair[1] = GL30C.glGenFramebuffers();
        }
    }

    private static void attachEndpoint(int fboTarget, int fbo, int attachment, Surface surface) {
        GL30C.glBindFramebuffer(fboTarget, fbo);
        GL30C.glFramebufferTexture2D(fboTarget, attachment, surface.glTarget(), surface.glName(), 0);
    }

    @Override
    public void close() {
        LumenGpu.assertOnRenderThread();
        for (int i = 0; i < fboPair.length; i++) {
            if (fboPair[i] != 0) {
                GL30C.glDeleteFramebuffers(fboPair[i]);
                fboPair[i] = 0;
            }
        }
    }
}
