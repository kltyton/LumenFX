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
    private int singleMipGlId;
    private final LumenAddressMode addressU;
    private final LumenAddressMode addressV;
    private final LumenFilterMode minFilter;
    private final LumenFilterMode magFilter;
    private final int maxAnisotropy;
    private final OptionalDouble maxLod;
    private final boolean useMips;
    private final int glWrapS;
    private final int glWrapT;
    private final int glMinFilter;
    private final int glSingleMipMinFilter;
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
        this.useMips = maxLod.isEmpty() || maxLod.getAsDouble() > 0.0;
        this.glSingleMipMinFilter = minFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST : GL11C.GL_LINEAR;
        this.glMinFilter = useMips
                ? (minFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST_MIPMAP_NEAREST : GL11C.GL_LINEAR_MIPMAP_LINEAR)
                : this.glSingleMipMinFilter;
        this.glMagFilter = magFilter == LumenFilterMode.NEAREST ? GL11C.GL_NEAREST : GL11C.GL_LINEAR;

        GLCapabilities caps = GL.getCapabilities();
        this.glId = DirectGlDispatch.genSampler(caps);
        if (this.glId != 0) {
            configureSamplerObject(caps, glId, glMinFilter, maxLod);
        }
    }

    private void configureSamplerObject(GLCapabilities caps, int samplerId, int minFilterEnum, OptionalDouble lodCap) {
        DirectGlDispatch.samplerParameteri(caps, samplerId, GL11C.GL_TEXTURE_WRAP_S, glWrapS);
        DirectGlDispatch.samplerParameteri(caps, samplerId, GL11C.GL_TEXTURE_WRAP_T, glWrapT);
        DirectGlDispatch.samplerParameteri(caps, samplerId, GL12C.GL_TEXTURE_WRAP_R, glWrapS);
        DirectGlDispatch.samplerParameteri(caps, samplerId, GL11C.GL_TEXTURE_MIN_FILTER, minFilterEnum);
        DirectGlDispatch.samplerParameteri(caps, samplerId, GL11C.GL_TEXTURE_MAG_FILTER, glMagFilter);
        if (lodCap.isPresent()) {
            DirectGlDispatch.samplerParameterf(caps, samplerId, GL12C.GL_TEXTURE_MAX_LOD, (float) lodCap.getAsDouble());
        }
        if (this.maxAnisotropy > 1 && (caps.OpenGL46 || caps.GL_EXT_texture_filter_anisotropic)) {
            float hwMax = GL11C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT);
            DirectGlDispatch.samplerParameterf(caps, samplerId, EXTTextureFilterAnisotropic.GL_TEXTURE_MAX_ANISOTROPY_EXT,
                    Math.min(this.maxAnisotropy, hwMax));
        }
    }

    /**
     * Returns a GL sampler handle safe for textures with {@code mipLevels} levels.
     * Single-mip textures (including external Minecraft DynamicTexture/SimpleTexture objects whose
     * GL_TEXTURE_MAX_LEVEL defaults to 1000) receive a non-mipmapped sibling sampler so OpenGL never
     * treats them as mipmap-incomplete black.
     */
    int glHandleForMipLevels(int mipLevels, GLCapabilities caps) {
        if (mipLevels > 1 || !useMips || glId == 0) {
            return glId;
        }
        if (singleMipGlId == 0) {
            singleMipGlId = DirectGlDispatch.genSampler(caps);
            if (singleMipGlId != 0) {
                configureSamplerObject(caps, singleMipGlId, glSingleMipMinFilter, OptionalDouble.of(0.0));
            }
        }
        return singleMipGlId != 0 ? singleMipGlId : glId;
    }

    /** Fallback for bare OpenGL 3.2 contexts without {@code GL_ARB_sampler_objects}. */
    void applyToBoundTexture(int target, GLCapabilities caps, int mipLevels) {
        boolean singleMip = mipLevels <= 1;
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_S, glWrapS);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_WRAP_T, glWrapT);
        if (target != GL11C.GL_TEXTURE_2D) {
            GL11C.glTexParameteri(target, GL12C.GL_TEXTURE_WRAP_R, glWrapS);
        }
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MIN_FILTER, singleMip ? glSingleMipMinFilter : glMinFilter);
        GL11C.glTexParameteri(target, GL11C.GL_TEXTURE_MAG_FILTER, glMagFilter);
        if (singleMip) {
            GL11C.glTexParameterf(target, GL12C.GL_TEXTURE_MAX_LOD, 0.0f);
        } else if (maxLod.isPresent()) {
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
        GLCapabilities caps = GL.getCapabilities();
        if (glId != 0) {
            DirectGlDispatch.deleteSampler(caps, glId);
        }
        if (singleMipGlId != 0) {
            DirectGlDispatch.deleteSampler(caps, singleMipGlId);
            singleMipGlId = 0;
        }
    }
}
