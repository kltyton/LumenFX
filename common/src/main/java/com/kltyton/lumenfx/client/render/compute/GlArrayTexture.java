package com.kltyton.lumenfx.client.render.compute;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL42C;

/** OpenGL array textures for compute resources and render attachments. */
final class GlArrayTexture {
    static final int TARGET = GL30C.GL_TEXTURE_2D_ARRAY;

    private GlArrayTexture() { }

    static LumenGpuTexture create(
            final LumenGpuDevice device,
            final String label,
            final LumenGpuFormat format,
            final int width,
            final int height,
            final int layers,
            final int mips,
            final boolean renderAttachment,
            final boolean storageWritable,
            final int maxSize,
            final int maxLayers
    ) {
        if (layers > maxLayers) {
            throw new IllegalArgumentException("Requested " + layers + " array layers, device supports " + maxLayers);
        }
        if (width > maxSize || height > maxSize) {
            throw new IllegalArgumentException("Requested " + width + "x" + height + " texture, device supports " + maxSize);
        }

        final int internal = format.glInternalFormat();
        final int external = format.glExternalFormat();
        final int type = format.glType();
        if (internal == 0 || external == 0 || type == 0) {
            throw new IllegalArgumentException("Format is not representable as a GL texture: " + format);
        }

        final int previousBinding = GL11C.glGetInteger(GL30C.GL_TEXTURE_BINDING_2D_ARRAY);
        final int id = GL11C.glGenTextures();
        try {
            GL11C.glBindTexture(TARGET, id);
            GL11C.glTexParameteri(TARGET, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(TARGET, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(TARGET, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            GL11C.glTexParameteri(TARGET, GL12C.GL_TEXTURE_MAX_LEVEL, mips - 1);
            GL42C.glTexStorage3D(TARGET, mips, internal, width, height, layers);
        } catch (RuntimeException error) {
            LumenGpu.deleteGlTexture(id);
            throw error;
        } finally {
            GL11C.glBindTexture(TARGET, previousBinding);
        }

        int usage = LumenGpuTexture.USAGE_TEXTURE_BINDING
                | (storageWritable ? ComputeUsage.STORAGE_IMAGE : 0)
                | LumenGpuTexture.USAGE_COPY_SRC
                | LumenGpuTexture.USAGE_COPY_DST
                | (renderAttachment ? LumenGpuTexture.USAGE_RENDER_ATTACHMENT : 0);
        return device.adoptGlTexture(id, TARGET, label, usage, format, width, height, layers, mips, true);
    }
}
