package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

/** LRU-cached OpenGL FBO pool keyed by color & depth attachment handles and mip levels. */
public final class DirectGlFramebufferCache {
    private static final int MAX_CACHED_FBOS = 128;

    private static final class Key {
        final int[] colorIds;
        final int[] colorMips;
        final int depthId;
        final int depthMip;
        final boolean depthStencil;
        final int hash;

        Key(int[] colorIds, int[] colorMips, int depthId, int depthMip, boolean depthStencil) {
            this.colorIds = colorIds;
            this.colorMips = colorMips;
            this.depthId = depthId;
            this.depthMip = depthMip;
            this.depthStencil = depthStencil;
            int h = Arrays.hashCode(colorIds);
            h = 31 * h + Arrays.hashCode(colorMips);
            h = 31 * h + depthId;
            h = 31 * h + depthMip;
            h = 31 * h + (depthStencil ? 1 : 0);
            this.hash = h;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof Key other)) return false;
            return depthId == other.depthId && depthMip == other.depthMip && depthStencil == other.depthStencil
                    && Arrays.equals(colorIds, other.colorIds) && Arrays.equals(colorMips, other.colorMips);
        }

        @Override
        public int hashCode() { return hash; }
    }

    private final Map<Key, Integer> cache = new LinkedHashMap<>(64, 0.75f, true);
    private int scratchReadFbo;
    private int scratchDrawFbo;

    public int getOrCreate(List<@Nullable LumenGpuTextureView> colors, @Nullable LumenGpuTextureView depth) {
        int colorCount = colors.size();
        int[] colorIds = new int[colorCount];
        int[] colorMips = new int[colorCount];
        for (int i = 0; i < colorCount; i++) {
            LumenGpuTextureView v = colors.get(i);
            if (v != null) {
                colorIds[i] = v.glHandle();
                colorMips[i] = v.baseMipLevel();
            }
        }
        int depthId = depth != null ? depth.glHandle() : 0;
        int depthMip = depth != null ? depth.baseMipLevel() : 0;
        boolean depthStencil = depth != null && depth.texture().getFormat().hasStencilAspect();

        Key key = new Key(colorIds, colorMips, depthId, depthMip, depthStencil);
        Integer existing = cache.get(key);
        if (existing != null) return existing;

        if (cache.size() >= MAX_CACHED_FBOS) {
            Iterator<Map.Entry<Key, Integer>> it = cache.entrySet().iterator();
            if (it.hasNext()) {
                int evicted = it.next().getValue();
                it.remove();
                GL30C.glDeleteFramebuffers(evicted);
            }
        }

        int fbo = GL30C.glGenFramebuffers();
        int prev = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, fbo);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var drawBuffers = stack.mallocInt(Math.max(1, colorCount));
            if (colorCount == 0) {
                GL11C.glDrawBuffer(GL11C.GL_NONE);
            } else {
                for (int i = 0; i < colorCount; i++) {
                    if (colorIds[i] != 0) {
                        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER,
                                GL30C.GL_COLOR_ATTACHMENT0 + i, GL11C.GL_TEXTURE_2D, colorIds[i], colorMips[i]);
                        drawBuffers.put(i, GL30C.GL_COLOR_ATTACHMENT0 + i);
                    } else {
                        drawBuffers.put(i, GL11C.GL_NONE);
                    }
                }
                GL20C.glDrawBuffers(drawBuffers);
            }
            if (depthId != 0) {
                int att = depthStencil ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT;
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, depthId, depthMip);
            }
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prev);
        }
        cache.put(key, fbo);
        return fbo;
    }

    public int scratchReadFbo() {
        if (scratchReadFbo == 0) scratchReadFbo = GL30C.glGenFramebuffers();
        return scratchReadFbo;
    }

    public int scratchDrawFbo() {
        if (scratchDrawFbo == 0) scratchDrawFbo = GL30C.glGenFramebuffers();
        return scratchDrawFbo;
    }

    public void clear() {
        for (int fbo : cache.values()) {
            GL30C.glDeleteFramebuffers(fbo);
        }
        cache.clear();
        if (scratchReadFbo != 0) { GL30C.glDeleteFramebuffers(scratchReadFbo); scratchReadFbo = 0; }
        if (scratchDrawFbo != 0) { GL30C.glDeleteFramebuffers(scratchDrawFbo); scratchDrawFbo = 0; }
    }

    public static void blitColor(int srcTex, int srcW, int srcH, int dstTex, int dstW, int dstH) {
        blitTexture(srcTex, srcW, srcH, dstTex, dstW, dstH, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_LINEAR);
    }

    public static void blitDepth(int srcTex, int srcW, int srcH, int dstTex, int dstW, int dstH) {
        blitTexture(srcTex, srcW, srcH, dstTex, dstW, dstH, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
    }

    private static void blitTexture(int srcTex, int srcW, int srcH, int dstTex, int dstW, int dstH,
                                    int attachment, int mask, int filter) {
        int prevRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int prevDraw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFbo = GL30C.glGenFramebuffers();
        int drawFbo = GL30C.glGenFramebuffers();
        try {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, attachment, GL11C.GL_TEXTURE_2D, srcTex, 0);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, attachment, GL11C.GL_TEXTURE_2D, dstTex, 0);
            GL30C.glBlitFramebuffer(0, 0, srcW, srcH, 0, 0, dstW, dstH, mask, filter);
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, prevRead);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prevDraw);
            GL30C.glDeleteFramebuffers(readFbo);
            GL30C.glDeleteFramebuffers(drawFbo);
        }
    }
}
