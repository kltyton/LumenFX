package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import java.util.OptionalDouble;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL33C;

/** Direct OpenGL 3.3+ sampler object implementation of {@link LumenGpuSampler}. */
public final class DirectGlSampler implements LumenGpuSampler {
    private final int glId;
    private final LumenAddressMode addressU;
    private final LumenAddressMode addressV;
    private final LumenFilterMode minFilter;
    private final LumenFilterMode magFilter;
    private final int maxAnisotropy;
    private final OptionalDouble maxLod;
    private boolean closed;

    public DirectGlSampler(LumenAddressMode addressU, LumenAddressMode addressV,
                           LumenFilterMode minFilter, LumenFilterMode magFilter,
                           int maxAnisotropy, OptionalDouble maxLod) {
        this.addressU = addressU;
        this.addressV = addressV;
        this.minFilter = minFilter;
        this.magFilter = magFilter;
        this.maxAnisotropy = Math.max(1, maxAnisotropy);
        this.maxLod = maxLod;
        this.glId = GL33C.glGenSamplers();

        GL33C.glSamplerParameteri(glId, GL11C.GL_TEXTURE_WRAP_S, toGlWrap(addressU));
        GL33C.glSamplerParameteri(glId, GL11C.GL_TEXTURE_WRAP_T, toGlWrap(addressV));
        GL33C.glSamplerParameteri(glId, GL12C.GL_TEXTURE_WRAP_R, toGlWrap(addressU));

        boolean useMips = maxLod.isEmpty() || maxLod.getAsDouble() > 0.0;
        int glMin = useMips
                ? (minFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST_MIPMAP_NEAREST : GL11C.GL_LINEAR_MIPMAP_LINEAR)
                : (minFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST : GL11C.GL_LINEAR);
        int glMag = magFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST : GL11C.GL_LINEAR;
        GL33C.glSamplerParameteri(glId, GL11C.GL_TEXTURE_MIN_FILTER, glMin);
        GL33C.glSamplerParameteri(glId, GL11C.GL_TEXTURE_MAG_FILTER, glMag);
        if (maxLod.isPresent()) {
            GL33C.glSamplerParameterf(glId, GL12C.GL_TEXTURE_MAX_LOD, (float) maxLod.getAsDouble());
        }
        if (this.maxAnisotropy > 1 && (GL.getCapabilities().OpenGL46 || GL.getCapabilities().GL_EXT_texture_filter_anisotropic)) {
            float hwMax = GL11C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
            GL33C.glSamplerParameterf(glId, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                    Math.min(this.maxAnisotropy, hwMax));
        }
    }

    private static int toGlWrap(LumenAddressMode mode) {
        return mode == LumenAddressMode.REPEAT ? GL11C.GL_REPEAT : GL12C.GL_CLAMP_TO_EDGE;
    }

    @Override public LumenAddressMode getAddressModeU() { return addressU; }
    @Override public LumenAddressMode getAddressModeV() { return addressV; }
    @Override public LumenFilterMode getMinFilter() { return minFilter; }
    @Override public LumenFilterMode getMagFilter() { return magFilter; }
    @Override public int getMaxAnisotropy() { return maxAnisotropy; }
    @Override public OptionalDouble getMaxLod() { return maxLod; }
    @Override public int glHandle() { return glId; }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        GL33C.glDeleteSamplers(glId);
    }
}
