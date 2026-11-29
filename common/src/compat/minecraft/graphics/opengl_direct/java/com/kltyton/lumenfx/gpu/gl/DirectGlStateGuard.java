package com.kltyton.lumenfx.gpu.gl;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL14C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.system.MemoryStack;

/**
 * Lightweight OpenGL state snapshot/restore guard isolating LumenFX HAL render passes from
 * legacy Minecraft 1.20.1 / 1.21.1 / 26.1.2 GlStateManager and Iris/Oculus/Sodium state.
 */
public final class DirectGlStateGuard implements AutoCloseable {
    private final int drawFbo;
    private final int readFbo;
    private final int program;
    private final int vao;
    private final int arrayBuffer;
    private final int activeTexture;
    private final int[] viewport = new int[4];
    private final int[] scissorBox = new int[4];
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
    private final boolean polygonOffsetFill;
    private final boolean[] colorMask = new boolean[4];
    private boolean restored;

    public DirectGlStateGuard() {
        this.drawFbo = GL11C.glGetInteger(GL30C.GL_DRAW_FRAMEBUFFER_BINDING);
        this.readFbo = GL11C.glGetInteger(GL30C.GL_READ_FRAMEBUFFER_BINDING);
        this.program = GL11C.glGetInteger(GL20C.GL_CURRENT_PROGRAM);
        this.vao = GL11C.glGetInteger(GL30C.GL_VERTEX_ARRAY_BINDING);
        this.arrayBuffer = GL11C.glGetInteger(GL15C.GL_ARRAY_BUFFER_BINDING);
        this.activeTexture = GL11C.glGetInteger(GL13C.GL_ACTIVE_TEXTURE);
        GL11C.glGetIntegerv(GL11C.GL_VIEWPORT, viewport);
        GL11C.glGetIntegerv(GL11C.GL_SCISSOR_BOX, scissorBox);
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
        this.polygonOffsetFill = GL11C.glIsEnabled(GL11C.GL_POLYGON_OFFSET_FILL);
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var mask = stack.malloc(4);
            GL11C.glGetBooleanv(GL11C.GL_COLOR_WRITEMASK, mask);
            for (int i = 0; i < 4; i++) colorMask[i] = mask.get(i) != 0;
        }
    }

    @Override
    public void close() {
        if (restored) return;
        restored = true;
        GL30C.glBindFramebuffer(GL30C.GL_DRAW_FRAMEBUFFER, drawFbo);
        GL30C.glBindFramebuffer(GL30C.GL_READ_FRAMEBUFFER, readFbo);
        GL20C.glUseProgram(program);
        GL30C.glBindVertexArray(vao);
        GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, arrayBuffer);
        GL13C.glActiveTexture(activeTexture);
        GL11C.glViewport(viewport[0], viewport[1], viewport[2], viewport[3]);
        GL11C.glScissor(scissorBox[0], scissorBox[1], scissorBox[2], scissorBox[3]);
        if (scissorTest) GL11C.glEnable(GL11C.GL_SCISSOR_TEST); else GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
        if (blend) GL11C.glEnable(GL11C.GL_BLEND); else GL11C.glDisable(GL11C.GL_BLEND);
        GL14C.glBlendFuncSeparate(blendSrcRgb, blendDstRgb, blendSrcAlpha, blendDstAlpha);
        GL20C.glBlendEquationSeparate(blendEqRgb, blendEqAlpha);
        if (depthTest) GL11C.glEnable(GL11C.GL_DEPTH_TEST); else GL11C.glDisable(GL11C.GL_DEPTH_TEST);
        GL11C.glDepthMask(depthMask);
        GL11C.glDepthFunc(depthFunc);
        if (cullFace) GL11C.glEnable(GL11C.GL_CULL_FACE); else GL11C.glDisable(GL11C.GL_CULL_FACE);
        if (polygonOffsetFill) GL11C.glEnable(GL11C.GL_POLYGON_OFFSET_FILL); else GL11C.glDisable(GL11C.GL_POLYGON_OFFSET_FILL);
        GL11C.glColorMask(colorMask[0], colorMask[1], colorMask[2], colorMask[3]);
        GL11C.glPolygonMode(GL11C.GL_FRONT_AND_BACK, GL11C.GL_FILL);
    }
}
