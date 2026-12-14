package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenTransientMemory;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuFence;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.opengl.GLCapabilities;

/** Direct LWJGL OpenGL 3.3–4.6 implementation of {@link LumenCommandEncoder}. */
public final class DirectGlCommandEncoder implements LumenCommandEncoder {
    private final DirectGlDevice device;

    DirectGlCommandEncoder(DirectGlDevice device) {
        this.device = device;
    }

    @Override public void submit() { GL11C.glFlush(); }
    @Override public LumenTransientMemory transientMemory() { return device.transientMemory(); }

    @Override
    public LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor) {
        return createRenderPass(LumenRenderPassDescriptor.create(label).withColorAttachment(color, clearColor));
    }

    @Override
    public LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor,
                                            @Nullable LumenGpuTextureView depth, OptionalDouble clearDepth) {
        LumenRenderPassDescriptor desc = LumenRenderPassDescriptor.create(label).withColorAttachment(color, clearColor);
        if (depth != null) desc.withDepthAttachment(depth, clearDepth);
        return createRenderPass(desc);
    }

    @Override
    public LumenRenderPass createRenderPass(Supplier<String> label, LumenGpuTextureView color, Optional<Vector4fc> clearColor,
                                            @Nullable LumenGpuTextureView depth, OptionalDouble clearDepth,
                                            LumenRenderPass.RenderArea area) {
        LumenRenderPassDescriptor desc = LumenRenderPassDescriptor.create(label)
                .withColorAttachment(color, clearColor)
                .withRenderArea(area);
        if (depth != null) desc.withDepthAttachment(depth, clearDepth);
        return createRenderPass(desc);
    }

    @Override
    public LumenRenderPass createRenderPass(LumenRenderPassDescriptor descriptor) {
        DirectGlStateGuard guard = new DirectGlStateGuard();
        List<LumenRenderPassDescriptor.Attachment<Optional<Vector4fc>>> colorAtts = descriptor.colorAttachments();
        List<@Nullable LumenGpuTextureView> colorViews = new ArrayList<>(colorAtts.size());
        int width = 0;
        int height = 0;
        for (int i = 0; i < colorAtts.size(); i++) {
            LumenGpuTextureView v = colorAtts.get(i).textureView();
            colorViews.add(v);
            if (v != null && width == 0) {
                width = v.getWidth(0);
                height = v.getHeight(0);
            }
        }
        LumenRenderPassDescriptor.Attachment<OptionalDouble> depthAtt = descriptor.depthAttachment();
        LumenGpuTextureView depthView = depthAtt != null ? depthAtt.textureView() : null;
        if (depthView != null && width == 0) {
            width = depthView.getWidth(0);
            height = depthView.getHeight(0);
        }

        int fbo = resolveExternalFbo(colorViews, depthView);
        if (fbo > 0) {
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
            if (GL30C.glCheckFramebufferStatus(GL30C.GL_DRAW_FRAMEBUFFER) != GL30C.GL_FRAMEBUFFER_COMPLETE) {
                fbo = device.framebufferCache().getOrCreate(colorViews, depthView);
                GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
            }
        } else {
            fbo = device.framebufferCache().getOrCreate(colorViews, depthView);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
        }

        LumenRenderPass.RenderArea area = descriptor.renderArea();
        if (area != null) {
            GL11C.glViewport(area.x(), area.y(), area.width(), area.height());
            GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
            GL11C.glScissor(area.x(), area.y(), area.width(), area.height());
        } else {
            GL11C.glViewport(0, 0, Math.max(1, width), Math.max(1, height));
            GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        }

        try (MemoryStack stack = MemoryStack.stackPush()) {
            for (int i = 0; i < colorAtts.size(); i++) {
                Optional<Vector4fc> clear = colorAtts.get(i).clearValue();
                if (clear.isPresent() && colorAtts.get(i).textureView() != null) {
                    Vector4fc c = clear.get();
                    GL11C.glColorMask(true, true, true, true);
                    GL30C.glClearBufferfv(GL11C.GL_COLOR, i, stack.floats(c.x(), c.y(), c.z(), c.w()));
                }
            }
            if (depthAtt != null && depthAtt.clearValue().isPresent() && depthView != null) {
                GL11C.glDepthMask(true);
                GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, stack.floats((float) depthAtt.clearValue().getAsDouble()));
            }
        }
        return new DirectGlRenderPass(device, guard, device.sharedVao());
    }

    @Override
    public void clearColorTexture(LumenGpuTexture texture, Vector4fc color) {
        try (DirectGlStateGuard ignored = new DirectGlStateGuard(); MemoryStack stack = MemoryStack.stackPush()) {
            int fbo = device.framebufferCache().scratchDrawFbo();
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0,
                    GL11C.GL_TEXTURE_2D, texture.glHandle(), 0);
            GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            GL11C.glColorMask(true, true, true, true);
            GL30C.glClearBufferfv(GL11C.GL_COLOR, 0, stack.floats(color.x(), color.y(), color.z(), color.w()));
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
        }
    }

    @Override
    public void clearDepthTexture(LumenGpuTexture texture, double depth) {
        try (DirectGlStateGuard ignored = new DirectGlStateGuard(); MemoryStack stack = MemoryStack.stackPush()) {
            int fbo = device.framebufferCache().scratchDrawFbo();
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
            int att = texture.getFormat().hasStencilAspect() ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT;
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, texture.glHandle(), 0);
            GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            GL11C.glDepthMask(true);
            GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, stack.floats((float) depth));
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, 0, 0);
        }
    }

    @Override
    public void clearColorAndDepthTextures(LumenGpuTexture color, Vector4fc clearColor, LumenGpuTexture depth, double clearDepth) {
        clearColorTexture(color, clearColor);
        clearDepthTexture(depth, clearDepth);
    }

    @Override
    public void clearColorAndDepthTextures(LumenGpuTexture color, Vector4fc clearColor, LumenGpuTexture depth, double clearDepth,
                                           int x, int y, int width, int height) {
        try (DirectGlStateGuard ignored = new DirectGlStateGuard(); MemoryStack stack = MemoryStack.stackPush()) {
            int fbo = device.framebufferCache().scratchDrawFbo();
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0,
                    GL11C.GL_TEXTURE_2D, color.glHandle(), 0);
            GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            int att = depth.getFormat().hasStencilAspect() ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT;
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, depth.glHandle(), 0);
            GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
            GL11C.glScissor(x, y, width, height);
            GL11C.glColorMask(true, true, true, true);
            GL11C.glDepthMask(true);
            GL30C.glClearBufferfv(GL11C.GL_COLOR, 0, stack.floats(clearColor.x(), clearColor.y(), clearColor.z(), clearColor.w()));
            GL30C.glClearBufferfv(GL11C.GL_DEPTH, 0, stack.floats((float) clearDepth));
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, 0, 0);
        }
    }

    @Override
    public void writeToBuffer(LumenGpuBufferSlice slice, ByteBuffer data) {
        int prev = GL11C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, slice.buffer().glHandle());
        try {
            GL15C.glBufferSubData(GL31C.GL_COPY_WRITE_BUFFER, slice.offset(), data);
        } finally {
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, prev);
        }
    }

    @Override
    public void copyToBuffer(LumenGpuBufferSlice source, LumenGpuBufferSlice destination) {
        int prevRead = GL11C.glGetInteger(GL31C.GL_COPY_READ_BUFFER);
        int prevWrite = GL11C.glGetInteger(GL31C.GL_COPY_WRITE_BUFFER);
        GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, source.buffer().glHandle());
        GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, destination.buffer().glHandle());
        try {
            GL31C.glCopyBufferSubData(GL31C.GL_COPY_READ_BUFFER, GL31C.GL_COPY_WRITE_BUFFER,
                    source.offset(), destination.offset(), Math.min(source.length(), destination.length()));
        } finally {
            GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, prevRead);
            GL15C.glBindBuffer(GL31C.GL_COPY_WRITE_BUFFER, prevWrite);
        }
    }

    @Override
    public void writeToTexture(LumenGpuTexture texture, ByteBuffer data, int mipLevel, int depthOrLayer,
                               int x, int y, int width, int height) {
        int target = texture instanceof DirectGlTexture glTex ? glTex.glTarget() : GL11C.GL_TEXTURE_2D;
        LumenGpuFormat fmt = texture.getFormat();
        int prevAlign = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        int prevRowLen = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
        int prevTex = GL11C.glGetInteger(target == GL30C.GL_TEXTURE_2D_ARRAY ? GL30C.GL_TEXTURE_BINDING_2D_ARRAY
                : (target == GL13C.GL_TEXTURE_CUBE_MAP ? GL13C.GL_TEXTURE_BINDING_CUBE_MAP : GL11C.GL_TEXTURE_BINDING_2D));
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 1);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, 0);
        GL11C.glBindTexture(target, texture.glHandle());
        try {
            if (target == GL30C.GL_TEXTURE_2D_ARRAY) {
                GL12C.glTexSubImage3D(target, mipLevel, x, y, depthOrLayer, width, height, 1,
                        fmt.glExternalFormat(), fmt.glType(), data);
            } else if (target == GL13C.GL_TEXTURE_CUBE_MAP) {
                GL11C.glTexSubImage2D(GL13C.GL_TEXTURE_CUBE_MAP_POSITIVE_X + depthOrLayer, mipLevel,
                        x, y, width, height, fmt.glExternalFormat(), fmt.glType(), data);
            } else {
                GL11C.glTexSubImage2D(target, mipLevel, x, y, width, height,
                        fmt.glExternalFormat(), fmt.glType(), data);
            }
        } finally {
            GL11C.glBindTexture(target, prevTex);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, prevAlign);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, prevRowLen);
        }
    }

    @Override
    public void copyBufferToTexture(LumenGpuBufferSlice source, int srcX, int srcY, int srcRowLength, int srcImageHeight,
                                    LumenGpuTexture destination, int mipLevel, int dstX, int dstY, int dstZ, int width, int height) {
        int target = destination instanceof DirectGlTexture glTex ? glTex.glTarget() : GL11C.GL_TEXTURE_2D;
        LumenGpuFormat fmt = destination.getFormat();
        int prevPbo = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        int prevAlign = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        int prevRowLen = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
        int prevSkipPix = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS);
        int prevSkipRows = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS);
        int prevTex = GL11C.glGetInteger(target == GL30C.GL_TEXTURE_2D_ARRAY ? GL30C.GL_TEXTURE_BINDING_2D_ARRAY
                : (target == GL13C.GL_TEXTURE_CUBE_MAP ? GL13C.GL_TEXTURE_BINDING_CUBE_MAP : GL11C.GL_TEXTURE_BINDING_2D));
        GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, source.buffer().glHandle());
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 1);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, Math.max(0, srcRowLength));
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, Math.max(0, srcX));
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, Math.max(0, srcY));
        GL11C.glBindTexture(target, destination.glHandle());
        try {
            if (target == GL30C.GL_TEXTURE_2D_ARRAY) {
                GL12C.glTexSubImage3D(target, mipLevel, dstX, dstY, dstZ, width, height, 1,
                        fmt.glExternalFormat(), fmt.glType(), source.offset());
            } else if (target == GL13C.GL_TEXTURE_CUBE_MAP) {
                GL11C.glTexSubImage2D(GL13C.GL_TEXTURE_CUBE_MAP_POSITIVE_X + dstZ, mipLevel,
                        dstX, dstY, width, height, fmt.glExternalFormat(), fmt.glType(), source.offset());
            } else {
                GL11C.glTexSubImage2D(target, mipLevel, dstX, dstY, width, height,
                        fmt.glExternalFormat(), fmt.glType(), source.offset());
            }
        } finally {
            GL11C.glBindTexture(target, prevTex);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, prevPbo);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, prevAlign);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, prevRowLen);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, prevSkipPix);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, prevSkipRows);
        }
    }

    @Override
    public void copyTextureToBuffer(LumenGpuTexture source, LumenGpuBuffer destination, long offset, Runnable callback, int mipLevel) {
        copyTextureToBuffer(source, destination, offset, callback, mipLevel,
                0, 0, source.getWidth(mipLevel), source.getHeight(mipLevel));
    }

    @Override
    public void copyTextureToBuffer(LumenGpuTexture source, LumenGpuBuffer destination, long offset, Runnable callback,
                                    int mipLevel, int x, int y, int width, int height) {
        LumenGpuFormat fmt = source.getFormat();
        int prevReadFbo = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int prevPbo = GL11C.glGetInteger(GL21C.GL_PIXEL_PACK_BUFFER_BINDING);
        int prevAlign = GL11C.glGetInteger(GL11C.GL_PACK_ALIGNMENT);
        int readFbo = device.framebufferCache().scratchReadFbo();
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFbo);
        int att = fmt.hasDepthAspect()
                ? (fmt.hasStencilAspect() ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT)
                : GL30C.GL_COLOR_ATTACHMENT0;
        GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, source.glHandle(), mipLevel);
        if (!fmt.hasDepthAspect()) {
            GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
        }
        GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, destination.glHandle());
        GL11C.glPixelStorei(GL11C.GL_PACK_ALIGNMENT, 1);
        try {
            GL11C.glReadPixels(x, y, width, height, fmt.glExternalFormat(), fmt.glType(), offset);
        } finally {
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, 0, 0);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, prevReadFbo);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_PACK_BUFFER, prevPbo);
            GL11C.glPixelStorei(GL11C.GL_PACK_ALIGNMENT, prevAlign);
        }
        if (callback != null) {
            callback.run();
        }
    }

    @Override
    public void copyTextureToTexture(LumenGpuTexture source, LumenGpuTexture destination, int mipLevel,
                                     int dstX, int dstY, int srcX, int srcY, int width, int height) {
        boolean depth = source.getFormat().hasDepthAspect() || destination.getFormat().hasDepthAspect();
        if (depth) {
            device.framebufferCache().copyDepthViaShader(
                    source.glHandle(), source.getWidth(mipLevel), source.getHeight(mipLevel),
                    srcX, srcY, width, height,
                    destination.glHandle(), mipLevel, dstX, dstY, width, height,
                    destination.getFormat().hasStencilAspect());
            return;
        }
        int srcTarget = source instanceof DirectGlTexture glSrc ? glSrc.glTarget() : GL11C.GL_TEXTURE_2D;
        int dstTarget = destination instanceof DirectGlTexture glDst ? glDst.glTarget() : GL11C.GL_TEXTURE_2D;
        GLCapabilities caps = GL.getCapabilities();
        if (DirectGlDispatch.copyImageRoute(caps) != DirectGlDispatch.Route.FALLBACK) {
            DirectGlDispatch.copyImageSubData(caps, source.glHandle(), srcTarget, mipLevel, srcX, srcY, 0,
                    destination.glHandle(), dstTarget, mipLevel, dstX, dstY, 0, width, height, 1);
            return;
        }
        int prevRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int prevDraw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFbo = device.framebufferCache().scratchReadFbo();
        int drawFbo = device.framebufferCache().scratchDrawFbo();
        int att = GL30C.GL_COLOR_ATTACHMENT0;
        int mask = GL11C.GL_COLOR_BUFFER_BIT;
        try {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, source.glHandle(), mipLevel);
            GL11C.glReadBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, destination.glHandle(), mipLevel);
            GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            GL30C.glBlitFramebuffer(srcX, srcY, srcX + width, srcY + height,
                    dstX, dstY, dstX + width, dstY + height, mask, GL11C.GL_NEAREST);
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, 0, 0);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, 0, 0);
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, prevRead);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prevDraw);
        }
    }

    private static int resolveExternalFbo(List<@Nullable LumenGpuTextureView> colorViews,
                                          @Nullable LumenGpuTextureView depthView) {
        if (colorViews.size() != 1) return 0;
        LumenGpuTextureView color = colorViews.get(0);
        if (color == null || color.baseMipLevel() != 0) return 0;
        if (!(color.texture() instanceof DirectGlTexture glColor)) return 0;
        int extFbo = glColor.externalFboId();
        if (extFbo <= 0) return 0;
        if (depthView != null) {
            if (depthView.baseMipLevel() != 0) return 0;
            if (!(depthView.texture() instanceof DirectGlTexture glDepth) || glDepth.externalFboId() != extFbo) {
                return 0;
            }
        }
        return extFbo;
    }

    @Override
    public LumenGpuFence createFence() {
        return new DirectGlFence();
    }
}
