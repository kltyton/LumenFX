package com.kltyton.lumenfx.gpu.gl;

import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GL32C;
import org.lwjgl.opengl.GL33C;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

/**
 * Lightweight OpenGL state snapshot/restore guard isolating LumenFX HAL render passes from
 * legacy Minecraft 1.20.1 / 1.21.1 / 26.1.2 GlStateManager, Blaze3D caches, and Iris/Oculus/Sodium state.
 * Lazily snapshots and restores every touched texture unit (2D, buffer, 2D-array, cubemap, sampler object)
 * and indexed uniform buffer binding slot with zero overhead when unused.
 */
public final class DirectGlStateGuard implements AutoCloseable {
    private static final int MAX_TRACKED_SLOTS = 64;

    private final GLCapabilities caps;
    private final boolean samplerObjectsSupported;
    private final int drawFbo;
    private final int readFbo;
    private final int program;
    private final int vao;
    private final int arrayBuffer;
    private final int elementArrayBuffer;
    private final int activeTexture;
    private final int[] viewport = new int[4];
    private final int[] scissorBox = new int[4];
    private final double[] depthRange = new double[2];
    private final boolean scissorTest;
    private final boolean blend;
    private final int blendSrcRgb;
    private final int blendDstRgb;
    private final int blendSrcAlpha;
    private final int blendDstAlpha;
    private final int blendEqRgb;
    private final int blendEqAlpha;
    private final boolean depthTest;
    private final boolean depthMask;
    private final int depthFunc;
    private final boolean cullFace;
    private final int cullFaceMode;
    private final int frontFace;
    private final boolean stencilTest;
    private final boolean colorLogicOp;
    private final boolean rasterizerDiscard;
    private final boolean depthClamp;
    private final boolean framebufferSrgb;
    private final boolean polygonOffsetFill;
    private final boolean[] colorMask = new boolean[4];

    private long savedTexUnitMask;
    private int @Nullable [] savedTex2d;
    private int @Nullable [] savedTexBuffer;
    private int @Nullable [] savedTex2dArray;
    private int @Nullable [] savedTexCube;
    private int @Nullable [] savedSampler;

    private long savedUboSlotMask;
    private int savedGeneralUbo;
    private int @Nullable [] savedUboBuffer;
    private long @Nullable [] savedUboStart;
    private long @Nullable [] savedUboSize;

    private boolean restored;

    public DirectGlStateGuard() {
        this.caps = GL.getCapabilities();
        this.samplerObjectsSupported = DirectGlDispatch.samplerObjectsRoute(caps) != DirectGlDispatch.Route.FALLBACK;
        this.drawFbo = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        this.readFbo = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        this.program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        this.vao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        this.arrayBuffer = GL11C.glGetInteger(GL15C.GL_ARRAY_BUFFER_BINDING);
        this.elementArrayBuffer = this.vao != 0 ? GL11C.glGetInteger(GL15C.GL_ELEMENT_ARRAY_BUFFER_BINDING) : 0;
        this.activeTexture = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, viewport);
        GL11C.glGetIntegerv(GL11C.GL_SCISSOR_BOX, scissorBox);
        GL11C.glGetDoublev(GL11C.GL_DEPTH_RANGE, depthRange);
        this.scissorTest = GL11C.glIsEnabled(GL11C.GL_SCISSOR_TEST);
        this.blend = GL11C.glIsEnabled(GL11C.GL_BLEND);
        this.blendSrcRgb = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_RGB);
        this.blendDstRgb = GL11C.glGetInteger(GL14C.GL_BLEND_DST_RGB);
        this.blendSrcAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_SRC_ALPHA);
        this.blendDstAlpha = GL11C.glGetInteger(GL14C.GL_BLEND_DST_ALPHA);
        this.blendEqRgb = GL11C.glGetInteger(GL20C.GL_BLEND_EQUATION_RGB);
        this.blendEqAlpha = GL11C.glGetInteger(GL20C.GL_BLEND_EQUATION_ALPHA);
        this.depthTest = GL11C.glIsEnabled(GL11C.GL_DEPTH_TEST);
        this.depthMask = GL11C.glGetBoolean(GL11C.GL_DEPTH_WRITEMASK);
        this.depthFunc = GL11C.glGetInteger(GL11C.GL_DEPTH_FUNC);
        this.cullFace = GL11C.glIsEnabled(GL11C.GL_CULL_FACE);
        this.cullFaceMode = GL11C.glGetInteger(GL11C.GL_CULL_FACE_MODE);
        this.frontFace = GL11C.glGetInteger(GL11C.GL_FRONT_FACE);
        this.stencilTest = GL11C.glIsEnabled(GL11C.GL_STENCIL_TEST);
        this.colorLogicOp = GL11C.glIsEnabled(GL11C.GL_COLOR_LOGIC_OP);
        this.rasterizerDiscard = GL11C.glIsEnabled(GL30C.GL_RASTERIZER_DISCARD);
        this.depthClamp = GL11C.glIsEnabled(GL32C.GL_DEPTH_CLAMP);
        this.framebufferSrgb = GL11C.glIsEnabled(GL30C.GL_FRAMEBUFFER_SRGB);
        this.polygonOffsetFill = GL11C.glIsEnabled(GL11C.GL_POLYGON_OFFSET_FILL);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, mask);
            for (int i = 0; i < 4; i++) colorMask[i] = mask.get(i) != 0;
        }
    }

    /**
     * Snapshots all texture and sampler bindings on {@code unit} before LumenFX modifies them.
     * Leaves {@code GL_TEXTURE0 + unit} active on return when first snapshotting.
     */
    public void saveTextureUnit(int unit) {
        if (unit < 0 || unit >= MAX_TRACKED_SLOTS) return;
        long bit = 1L << unit;
        if ((savedTexUnitMask & bit) != 0L) return;
        if (savedTex2d == null) {
            savedTex2d = new int[MAX_TRACKED_SLOTS];
            savedTexBuffer = new int[MAX_TRACKED_SLOTS];
            savedTex2dArray = new int[MAX_TRACKED_SLOTS];
            savedTexCube = new int[MAX_TRACKED_SLOTS];
            if (samplerObjectsSupported) {
                savedSampler = new int[MAX_TRACKED_SLOTS];
            }
        }
        savedTexUnitMask |= bit;
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        savedTex2d[unit] = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        savedTexBuffer[unit] = GL11C.glGetInteger(GL31C.GL_TEXTURE_BINDING_BUFFER);
        savedTex2dArray[unit] = GL11C.glGetInteger(GL30C.GL_TEXTURE_BINDING_2D_ARRAY);
        savedTexCube[unit] = GL11C.glGetInteger(GL13C.GL_TEXTURE_BINDING_CUBE_MAP);
        if (samplerObjectsSupported) {
            savedSampler[unit] = GL11C.glGetInteger(GL33C.GL_SAMPLER_BINDING);
        }
    }

    /**
     * Snapshots indexed UBO binding {@code slot} (and the general {@code GL_UNIFORM_BUFFER} binding
     * on first call) before LumenFX modifies it.
     */
    public void saveUboSlot(int slot) {
        if (slot < 0 || slot >= MAX_TRACKED_SLOTS) return;
        long bit = 1L << slot;
        if ((savedUboSlotMask & bit) != 0L) return;
        if (savedUboBuffer == null) {
            savedGeneralUbo = GL11C.glGetInteger(GL31C.GL_UNIFORM_BUFFER_BINDING);
            savedUboBuffer = new int[MAX_TRACKED_SLOTS];
            savedUboStart = new long[MAX_TRACKED_SLOTS];
            savedUboSize = new long[MAX_TRACKED_SLOTS];
        }
        savedUboSlotMask |= bit;
        savedUboBuffer[slot] = GL30C.glGetIntegeri(GL31C.GL_UNIFORM_BUFFER_BINDING, slot);
        savedUboStart[slot] = GL32C.glGetInteger64i(GL31C.GL_UNIFORM_BUFFER_START, slot);
        savedUboSize[slot] = GL32C.glGetInteger64i(GL31C.GL_UNIFORM_BUFFER_SIZE, slot);
    }

    @Override
    public void close() {
        if (restored) return;
        restored = true;
        if (savedTexUnitMask != 0L) {
            long mask = savedTexUnitMask;
            while (mask != 0L) {
                int unit = Long.numberOfTrailingZeros(mask);
                GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
                GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, savedTex2d[unit]);
                GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, savedTexBuffer[unit]);
                GL11C.glBindTexture(GL30C.GL_TEXTURE_2D_ARRAY, savedTex2dArray[unit]);
                GL11C.glBindTexture(GL13C.GL_TEXTURE_CUBE_MAP, savedTexCube[unit]);
                if (samplerObjectsSupported) {
                    DirectGlDispatch.bindSampler(caps, unit, savedSampler[unit]);
                }
                mask &= (mask - 1L);
            }
        }
        if (savedUboSlotMask != 0L) {
            long mask = savedUboSlotMask;
            while (mask != 0L) {
                int slot = Long.numberOfTrailingZeros(mask);
                int buf = savedUboBuffer[slot];
                long size = savedUboSize[slot];
                if (buf != 0 && size > 0L) {
                    GL30C.glBindBufferRange(GL31C.GL_UNIFORM_BUFFER, slot, buf, savedUboStart[slot], size);
                } else {
                    GL30C.glBindBufferBase(GL31C.GL_UNIFORM_BUFFER, slot, buf);
                }
                mask &= (mask - 1L);
            }
            GL15C.glBindBuffer(GL31C.GL_UNIFORM_BUFFER, savedGeneralUbo);
        }
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFbo);
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFbo);
        GL20C.glUseProgram(program);
        GL30C.glBindVertexArray(vao);
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, arrayBuffer);
        if (vao != 0) {
            GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, elementArrayBuffer);
        }
        GL13C.glActiveTexture(activeTexture);
        GL11C.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        GL11C.glScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
        GL11C.glDepthRange(depthRange[0], depthRange[1]);
        if (scissorTest) GL11C.glEnable(GL11C.GL_SCISSOR_TEST); else GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        if (blend) GL11C.glEnable(GL11C.GL_BLEND); else GL11C.glDisable(GL11C.GL_BLEND);
        GL14C.glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
        GL20C.glBlendEquationSeparate(blendEqRgb, blendEqAlpha);
        if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthMask(depthMask);
        GL11C.glDepthFunc(depthFunc);
        if (cullFace) GL11C.glEnable(GL11C.GL_CULL_FACE); else GL11C.glDisable(GL11C.GL_CULL_FACE);
        GL11C.glCullFace(cullFaceMode);
        GL11C.glFrontFace(frontFace);
        if (stencilTest) GL11C.glEnable(GL11C.GL_STENCIL_TEST); else GL11C.glDisable(GL11C.GL_STENCIL_TEST);
        if (colorLogicOp) GL11C.glEnable(GL11C.GL_COLOR_LOGIC_OP); else GL11C.glDisable(GL11C.GL_COLOR_LOGIC_OP);
        if (rasterizerDiscard) GL11C.glEnable(GL30C.GL_RASTERIZER_DISCARD); else GL11C.glDisable(GL30C.GL_RASTERIZER_DISCARD);
        if (depthClamp) GL11C.glEnable(GL32C.GL_DEPTH_CLAMP); else GL11C.glDisable(GL32C.GL_DEPTH_CLAMP);
        if (framebufferSrgb) GL11C.glEnable(GL30C.GL_FRAMEBUFFER_SRGB); else GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
        if (polygonOffsetFill) GL11C.glEnable(GL11C.GL_POLYGON_OFFSET_FILL); else GL11C.glDisable(GL11C.GL_POLYGON_OFFSET_FILL);
        GL11C.glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        GL11C.glPolygonMode(GL11C.GL_FRONT_AND_BACK, GL11C.GL_FILL);
    }
}
