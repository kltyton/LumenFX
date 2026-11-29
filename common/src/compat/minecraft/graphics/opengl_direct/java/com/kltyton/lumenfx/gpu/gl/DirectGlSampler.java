package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import java.util.OptionalDouble;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Direct OpenGL 3.2–4.6 sampler implementation of {@link LumenGpuSampler}.
 * Uses GL 3.3 / {@code GL_ARB_sampler_objects} when available and falls back cleanly
 * to texture-bound parameter application on bare OpenGL 3.2 contexts.
 */
public final class DirectGlSampler implements LumenGpuSampler {
    private final int glId;
    private final LumenAddressMode addressU;
    private final LumenAddressMode addressV;
    private final LumenFilterMode minFilter;
    private final LumenFilterMode magFilter;
    private final int maxAnisotropy;
    private final OptionalDouble maxLod;
    private final int glWrapS;
    private final int glWrapT;
    private final int glMinFilter;
    private final int glMagFilter;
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
        this.glWrapS = toGlWrap(addressU);
        this.glWrapT = toGlWrap(addressV);
        boolean useMips = maxLod.isEmpty() || maxLod.getAsDouble() > 0.0;
        this.glMinFilter = useMips
                ? (minFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST_MIPMAP_NEAREST : GL11C.GL_LINEAR_MIPMAP_LINEAR)
                : (minFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST : GL11C.GL_LINEAR);
        this.glMagFilter = magFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST : GL11C.GL_LINEAR;

        GLCapabilities caps = GL.getCapabilities();
        this.glId = DirectGlDispatch.genSampler(caps);
        if (this.glId != 0) {
            DirectGlDispatch.samplerParameteri(caps, glId, GL11C.GL_TEXTURE_WRAP_S, glWrapS);
            DirectGlDispatch.samplerParameteri(caps, glId, GL11C.GL_TEXTURE_WRAP_T, glWrapT);
            DirectGlDispatch.samplerParameteri(caps, glId, GL12C.GL_TEXTURE_WRAP_R, glWrapS);
            DirectGlDispatch.samplerParameteri(caps, glId, GL11C.GL_TEXTURE_MIN_FILTER, glMinFilter);
            DirectGlDispatch.samplerParameteri(caps, glId, GL11C.GL_TEXTURE_MAG_FILTER, glMagFilter);
            if (maxLod.isPresent()) {
                DirectGlDispatch.samplerParameterf(caps, glId, GL12C.GL_TEXTURE_MAX_LOD, (float) maxLod.getAsDouble());
            }
            if (this.maxAnisotropy > 1 && (caps.OpenGL46 || caps.GL_EXT_texture_filter_anisotropic)) {
                float hwMax = GL11C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
                DirectGlDispatch.samplerParameterf(caps, glId, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                        Math.min(this.maxAnisotropy, hwMax));
            }
        }
    }

    /** Fallback for bare OpenGL 3.2 contexts without {@code GL_ARB_sampler_objects}. */
    void applyToBoundTexture(int target, GLCapabilities caps) {
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_S, glWrapS);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_T, glWrapT);
        if (target != GL11C.GL_TEXTURE_2D) {
            GL11C.glTexParameteri(target, GL12C.GL_TEXTURE_WRAP_R, glWrapS);
        }
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MIN_FILTER, glMinFilter);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MAG_FILTER, glMagFilter);
        if (maxLod.isPresent()) {
            GL11C.glTexParameterf(target, GL12C.GL_TEXTURE_MAX_LOD, (float) maxLod.getAsDouble());
        }
        if (this.maxAnisotropy > 1 && (caps.OpenGL46 || caps.GL_EXT_texture_filter_anisotropic)) {
            float hwMax = GL11C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
            GL11C.glTexParameterf(target, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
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
        if (glId != 0) {
            DirectGlDispatch.deleteSampler(GL.getCapabilities(), glId);
        }
    }
}
