package com.kltyton.lumenfx.client.render.compute;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL42C;

/** Compute-owned immutable 2D storage; required for real glTextureView mip subresources. */
final class GlImmutableTexture2D {
    private GlImmutableTexture2D() { }

    static LumenGpuTexture create(
            final LumenGpuDevice device,
            final String label,
            final LumenGpuFormat format,
            final int width,
            final int height,
            final int mips,
            final boolean renderAttachment
    ) {
        final int internal = format.glInternalFormat();
        final int external = format.glExternalFormat();
        final int type = format.glType();
        if (internal == 0 || external == 0 || type == 0) {
            throw new IllegalArgumentException("Format is not representable as a GL 2D texture: " + format);
        }

        final int previousBinding = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        final int id = GL11C.glGenTextures();
        try {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, mips - 1);
            GL42C.glTexStorage2D(GL11C.GL_TEXTURE_2D, mips, internal, width, height);
        } catch (RuntimeException error) {
            LumenGpu.deleteGlTexture(id);
            throw error;
        } finally {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, previousBinding);
        }

        int usage = ComputeUsage.STORAGE_IMAGE
                | LumenGpuTexture.USAGE_TEXTURE_BINDING
                | LumenGpuTexture.USAGE_COPY_SRC
                | LumenGpuTexture.USAGE_COPY_DST
                | (renderAttachment ? LumenGpuTexture.USAGE_RENDER_ATTACHMENT : 0);
        return device.adoptGlTexture(id, GL11C.GL_TEXTURE_2D, label, usage, format, width, height, 1, mips, true);
    }
}
