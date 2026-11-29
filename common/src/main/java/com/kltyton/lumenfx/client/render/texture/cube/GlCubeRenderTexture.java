package com.kltyton.lumenfx.client.render.texture.cube;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL42C;

/** Immutable OpenGL cube allocation managed via {@link LumenGpuDevice#adoptGlTexture}. */
final class GlCubeRenderTexture {
    private GlCubeRenderTexture() { }

    static LumenGpuTexture create(LumenGpuDevice device, String label, LumenGpuFormat format, int size) {
        return create(device, label, format, size, 1, false);
    }

    static LumenGpuTexture create(LumenGpuDevice device, String label, LumenGpuFormat format, int size, int mips, boolean writable) {
        int maximum = Math.min(device.getDeviceInfo().limits().maxTextureSizeForFormat(format),
                GL11C.glGetInteger(GL13C.GL_MAX_CUBE_MAP_TEXTURE_SIZE));
        if (size <= 0 || size > maximum) throw new IllegalArgumentException("Cube texture size " + size + " exceeds valid device range 1.." + maximum);
        if (mips < 1 || mips > 32 - Integer.numberOfLeadingZeros(size)) throw new IllegalArgumentException("Invalid cube mip count");
        while (GL11C.glGetError() != GL11C.GL_NO_ERROR) { }
        int previous = GL11C.glGetInteger(GL13C.GL_TEXTURE_BINDING_CUBE_MAP);
        int id = GL11C.glGenTextures();
        try {
            GL11C.glBindTexture(GL13C.GL_TEXTURE_CUBE_MAP, id);
            GL11C.glTexParameteri(GL13C.GL_TEXTURE_CUBE_MAP, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL13C.GL_TEXTURE_CUBE_MAP, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL13C.GL_TEXTURE_CUBE_MAP, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            GL11C.glTexParameteri(GL13C.GL_TEXTURE_CUBE_MAP, GL12C.GL_TEXTURE_MAX_LEVEL, mips - 1);
            GL42C.glTexStorage2D(GL13C.GL_TEXTURE_CUBE_MAP, mips, format.glInternalFormat(), size, size);
            int error = GL11C.glGetError();
            if (error != GL11C.GL_NO_ERROR) throw new IllegalStateException("OpenGL cube allocation failed for " + label + ": " + error);
        } catch (RuntimeException | Error failure) {
            LumenGpu.deleteGlTexture(id);
            throw failure;
        } finally {
            GL11C.glBindTexture(GL13C.GL_TEXTURE_CUBE_MAP, previous);
        }
        int usage = LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING
                | LumenGpuTexture.USAGE_CUBEMAP_COMPATIBLE | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST
                | (writable ? ComputeUsage.STORAGE_IMAGE : 0);
        return device.adoptGlTexture(id, GL13C.GL_TEXTURE_CUBE_MAP, label, usage, format, size, size, 6, mips, true);
    }
}
