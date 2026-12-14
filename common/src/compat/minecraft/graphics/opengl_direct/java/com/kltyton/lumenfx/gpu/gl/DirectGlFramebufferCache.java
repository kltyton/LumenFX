package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Arrays;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;
import com.kltyton.lumenfx.gpu.LumenGpuBootstrap;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

/**
 * LRU-cached OpenGL FBO pool keyed by color & depth attachment handles, mip levels, and dimensions.
 * Validates completeness on cache hit to recover cleanly from external MC RenderTarget resize/reload,
 * and provides format-agnostic shader depth blitting across mismatched GL depth formats (e.g. D24 -> D32F).
 */
public final class DirectGlFramebufferCache {
    private static final int MAX_CACHED_FBOS = 128;

    private static final String DEPTH_BLIT_VS = """
            #version 150 core
            out vec2 vUv;
            void main() {
                vec2 pos = vec2((gl_VertexID == 1) ? 3.0 : -1.0, (gl_VertexID == 2) ? 3.0 : -1.0);
                vUv = pos * 0.5 + 0.5;
                gl_Position = vec4(pos, 0.0, 1.0);
            }
            """;

    private static final String DEPTH_BLIT_FS = """
            #version 150 core
            uniform sampler2D uDepthTex;
            uniform vec4 uUvRect;
            in vec2 vUv;
            void main() {
                vec2 uv = uUvRect.xy + vUv * uUvRect.zw;
                gl_FragDepth = texture(uDepthTex, uv).r;
            }
            """;

    private static final class Key {
        final int[] colorIds;
        final int[] colorMips;
        final int[] colorWidths;
        final int[] colorHeights;
        final int depthId;
        final int depthMip;
        final int depthWidth;
        final int depthHeight;
        final boolean depthStencil;
        final int hash;

        Key(int[] colorIds, int[] colorMips, int[] colorWidths, int[] colorHeights,
            int depthId, int depthMip, int depthWidth, int depthHeight, boolean depthStencil) {
            this.colorIds = colorIds;
            this.colorMips = colorMips;
            this.colorWidths = colorWidths;
            this.colorHeights = colorHeights;
            this.depthId = depthId;
            this.depthMip = depthMip;
            this.depthWidth = depthWidth;
            this.depthHeight = depthHeight;
            this.depthStencil = depthStencil;
            int h = Arrays.hashCode(colorIds);
            h = 31 * h + Arrays.hashCode(colorMips);
            h = 31 * h + Arrays.hashCode(colorWidths);
            h = 31 * h + Arrays.hashCode(colorHeights);
            h = 31 * h + depthId;
            h = 31 * h + depthMip;
            h = 31 * h + depthWidth;
            h = 31 * h + depthHeight;
            h = 31 * h + (depthStencil ? 1 : 0);
            this.hash = h;
        }

        @Override
        public boolean equals(Object obj) {
            if (this == obj) return true;
            if (!(obj instanceof Key other)) return false;
            return depthId == other.depthId && depthMip == other.depthMip
                    && depthWidth == other.depthWidth && depthHeight == other.depthHeight
                    && depthStencil == other.depthStencil
                    && Arrays.equals(colorIds, other.colorIds)
                    && Arrays.equals(colorMips, other.colorMips)
                    && Arrays.equals(colorWidths, other.colorWidths)
                    && Arrays.equals(colorHeights, other.colorHeights);
        }

        @Override
        public int hashCode() { return hash; }
    }

    private final Map<Key, Integer> cache = new LinkedHashMap<>(64, 0.75f, true);
    private int scratchReadFbo;
    private int scratchDrawFbo;
    private int depthBlitProgram;
    private int depthBlitSamplerLoc = -1;
    private int depthBlitRectLoc = -1;
    private int depthBlitVao;

    public int getOrCreate(List<@Nullable LumenGpuTextureView> colors, @Nullable LumenGpuTextureView depth) {
        int colorCount = colors.size();
        int[] colorIds = new int[colorCount];
        int[] colorMips = new int[colorCount];
        int[] colorWidths = new int[colorCount];
        int[] colorHeights = new int[colorCount];
        for (int i = 0; i < colorCount; i++) {
            LumenGpuTextureView v = colors.get(i);
            if (v != null) {
                colorIds[i] = v.glHandle();
                colorMips[i] = v.baseMipLevel();
                colorWidths[i] = v.getWidth(0);
                colorHeights[i] = v.getHeight(0);
            }
        }
        int depthId = depth != null ? depth.glHandle() : 0;
        int depthMip = depth != null ? depth.baseMipLevel() : 0;
        int depthWidth = depth != null ? depth.getWidth(0) : 0;
        int depthHeight = depth != null ? depth.getHeight(0) : 0;
        boolean depthStencil = depth != null && depth.texture().getFormat().hasStencilAspect();

        Key key = new Key(colorIds, colorMips, colorWidths, colorHeights,
                depthId, depthMip, depthWidth, depthHeight, depthStencil);
        Integer existing = cache.get(key);
        if (existing != null) {
            int prev = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, existing);
            try {
                if (GL30C.glCheckFramebufferStatus(GL30C.GL_DRAW_FRAMEBUFFER) == GL30C.GL_FRAMEBUFFER_COMPLETE) {
                    return existing;
                }
                attachToBoundFbo(colorCount, colorIds, colorMips, depthId, depthMip, depthStencil);
            } finally {
                GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prev);
            }
            return existing;
        }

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
        try {
            attachToBoundFbo(colorCount, colorIds, colorMips, depthId, depthMip, depthStencil);
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prev);
        }
        cache.put(key, fbo);
        return fbo;
    }

    private static void attachToBoundFbo(int colorCount, int[] colorIds, int[] colorMips,
                                         int depthId, int depthMip, boolean depthStencil) {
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
                        GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER,
                                GL30C.GL_COLOR_ATTACHMENT0 + i, GL11C.GL_TEXTURE_2D, 0, 0);
                        drawBuffers.put(i, GL11C.GL_NONE);
                    }
                }
                GL20C.glDrawBuffers(drawBuffers);
            }
            if (depthId != 0) {
                int att = depthStencil ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT;
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, att, GL11C.GL_TEXTURE_2D, depthId, depthMip);
            } else {
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, 0, 0);
            }
        }
    }

    public int scratchReadFbo() {
        if (scratchReadFbo == 0) scratchReadFbo = GL30C.glGenFramebuffers();
        return scratchReadFbo;
    }

    public int scratchDrawFbo() {
        if (scratchDrawFbo == 0) scratchDrawFbo = GL30C.glGenFramebuffers();
        return scratchDrawFbo;
    }

    /**
     * Format-agnostic depth texture copy via a fullscreen triangle shader.
     * Works seamlessly across mismatched GL depth internal formats (e.g. MC 1.20.1/1.21.1
     * {@code GL_DEPTH_COMPONENT24} / {@code GL_DEPTH24_STENCIL8} to LumenFX {@code GL_DEPTH_COMPONENT32F})
     * where {@code glCopyImageSubData} and {@code glBlitFramebuffer} both fail with {@code GL_INVALID_OPERATION}.
     */
    public void copyDepthViaShader(int srcTex, int srcTexWidth, int srcTexHeight,
                                   int srcX, int srcY, int copyWidth, int copyHeight,
                                   int dstTex, int dstMipLevel, int dstX, int dstY,
                                   int dstCopyWidth, int dstCopyHeight, boolean dstDepthStencil) {
        if (srcTex == 0 || dstTex == 0 || copyWidth <= 0 || copyHeight <= 0
                || dstCopyWidth <= 0 || dstCopyHeight <= 0) {
            return;
        }
        ensureDepthBlitProgram();
        if (depthBlitProgram == 0) {
            blitDepthRaw(srcTex, srcX, srcY, copyWidth, copyHeight, dstTex, dstMipLevel, dstX, dstY, dstCopyWidth, dstCopyHeight);
            return;
        }
        int drawFbo = scratchDrawFbo();
        int dstAtt = dstDepthStencil ? GL30C.GL_DEPTH_STENCIL_ATTACHMENT : GL30C.GL_DEPTH_ATTACHMENT;
        try (DirectGlStateGuard guard = new DirectGlStateGuard()) {
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_TEXTURE_2D, 0, 0);
            GL11C.glDrawBuffer(GL11C.GL_NONE);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, dstAtt, GL11C.GL_TEXTURE_2D, dstTex, dstMipLevel);

            GL11C.glViewport(dstX, dstY, dstCopyWidth, dstCopyHeight);
            GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
            GL11C.glDisable(GL11C.GL_BLEND);
            GL11C.glDisable(GL11C.GL_CULL_FACE);
            GL11C.glDisable(GL11C.GL_STENCIL_TEST);
            GL11C.glColorMask(false, false, false, false);
            GL11C.glEnable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthFunc(GL11C.GL_ALWAYS);
            GL11C.glDepthMask(true);
            GL11C.glDepthRange(0.0, 1.0);

            guard.saveTextureUnit(0);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, srcTex);
            int prevMin = GL11C.glGetTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER);
            int prevMag = GL11C.glGetTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER);
            int prevCmp = GL11C.glGetTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE);
            if (prevMin != GL11C.GL_NEAREST) GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            if (prevMag != GL11C.GL_NEAREST) GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            if (prevCmp != GL11C.GL_NONE) GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, GL11C.GL_NONE);

            GLCapabilities caps = GL.getCapabilities();
            if (DirectGlDispatch.samplerObjectsRoute(caps) != DirectGlDispatch.Route.FALLBACK) {
                DirectGlDispatch.bindSampler(caps, 0, 0);
            }
            try {
                float invW = 1.0f / Math.max(1, srcTexWidth);
                float invH = 1.0f / Math.max(1, srcTexHeight);
                GL20C.glUseProgram(depthBlitProgram);
                if (depthBlitSamplerLoc >= 0) GL20C.glUniform1i(depthBlitSamplerLoc, 0);
                if (depthBlitRectLoc >= 0) {
                    GL20C.glUniform4f(depthBlitRectLoc,
                            srcX * invW, srcY * invH, copyWidth * invW, copyHeight * invH);
                }
                GL30C.glBindVertexArray(depthBlitVao);
                GL11C.glDrawArrays(GL11C.GL_TRIANGLES, 0, 3);
            } finally {
                if (prevMin != GL11C.GL_NEAREST) GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, prevMin);
                if (prevMag != GL11C.GL_NEAREST) GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, prevMag);
                if (prevCmp != GL11C.GL_NONE) GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL14C.GL_TEXTURE_COMPARE_MODE, prevCmp);
                GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, dstAtt, GL11C.GL_TEXTURE_2D, 0, 0);
                GL11C.glDrawBuffer(GL30C.GL_COLOR_ATTACHMENT0);
            }
        }
    }

    private void ensureDepthBlitProgram() {
        if (depthBlitProgram != 0) return;
        int vs = compileShader(GL20C.GL_VERTEX_SHADER, DEPTH_BLIT_VS);
        int fs = compileShader(GL20C.GL_FRAGMENT_SHADER, DEPTH_BLIT_FS);
        if (vs == 0 || fs == 0) {
            if (vs != 0) GL20C.glDeleteShader(vs);
            if (fs != 0) GL20C.glDeleteShader(fs);
            return;
        }
        int prog = GL20C.glCreateProgram();
        GL20C.glAttachShader(prog, vs);
        GL20C.glAttachShader(prog, fs);
        GL20C.glLinkProgram(prog);
        GL20C.glDeleteShader(vs);
        GL20C.glDeleteShader(fs);
        if (GL20C.glGetProgrami(prog, GL20C.GL_LINK_STATUS) == GL11C.GL_FALSE) {
            GL20C.glDeleteProgram(prog);
            return;
        }
        depthBlitProgram = prog;
        depthBlitSamplerLoc = GL20C.glGetUniformLocation(prog, "uDepthTex");
        depthBlitRectLoc = GL20C.glGetUniformLocation(prog, "uUvRect");
        depthBlitVao = GL30C.glGenVertexArrays();
    }

    private static int compileShader(int type, String src) {
        int s = GL20C.glCreateShader(type);
        GL20C.glShaderSource(s, src);
        GL20C.glCompileShader(s);
        if (GL20C.glGetShaderi(s, GL20C.GL_COMPILE_STATUS) == GL11C.GL_FALSE) {
            GL20C.glDeleteShader(s);
            return 0;
        }
        return s;
    }

    public void clear() {
        for (int fbo : cache.values()) {
            GL30C.glDeleteFramebuffers(fbo);
        }
        cache.clear();
        if (scratchReadFbo != 0) { GL30C.glDeleteFramebuffers(scratchReadFbo); scratchReadFbo = 0; }
        if (scratchDrawFbo != 0) { GL30C.glDeleteFramebuffers(scratchDrawFbo); scratchDrawFbo = 0; }
        if (depthBlitProgram != 0) { GL20C.glDeleteProgram(depthBlitProgram); depthBlitProgram = 0; }
        if (depthBlitVao != 0) { GL30C.glDeleteVertexArrays(depthBlitVao); depthBlitVao = 0; }
    }

    public static void blitColor(int srcTex, int srcW, int srcH, int dstTex, int dstW, int dstH) {
        blitTexture(srcTex, srcW, srcH, dstTex, dstW, dstH, GL30C.GL_COLOR_ATTACHMENT0, GL11C.GL_COLOR_BUFFER_BIT, GL11C.GL_LINEAR);
    }

    public static void blitDepth(int srcTex, int srcW, int srcH, int dstTex, int dstW, int dstH) {
        var backend = LumenGpuBootstrap.directBackend();
        if (backend != null) {
            backend.directDevice().framebufferCache().copyDepthViaShader(
                    srcTex, srcW, srcH, 0, 0, srcW, srcH,
                    dstTex, 0, 0, 0, dstW, dstH, false);
            return;
        }
        blitDepthRaw(srcTex, 0, 0, srcW, srcH, dstTex, 0, 0, 0, dstW, dstH);
    }

    private static void blitDepthRaw(int srcTex, int srcX, int srcY, int srcW, int srcH,
                                     int dstTex, int dstMip, int dstX, int dstY, int dstW, int dstH) {
        int prevRead = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        int prevDraw = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        int readFbo = GL30C.glGenFramebuffers();
        int drawFbo = GL30C.glGenFramebuffers();
        try {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_READ_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, srcTex, 0);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFbo);
            GL30C.glFramebufferTexture2D(GL30C.GL_DRAW_FRAMEBUFFER, GL30C.GL_DEPTH_ATTACHMENT, GL11C.GL_TEXTURE_2D, dstTex, dstMip);
            GL30C.glBlitFramebuffer(srcX, srcY, srcX + srcW, srcY + srcH,
                    dstX, dstY, dstX + dstW, dstY + dstH, GL11C.GL_DEPTH_BUFFER_BIT, GL11C.GL_NEAREST);
        } finally {
            GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, prevRead);
            GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, prevDraw);
            GL30C.glDeleteFramebuffers(readFbo);
            GL30C.glDeleteFramebuffers(drawFbo);
        }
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
