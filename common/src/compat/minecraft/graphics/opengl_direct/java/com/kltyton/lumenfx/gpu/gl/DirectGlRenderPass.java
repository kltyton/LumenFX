package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendEquation;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenIndexType;
import com.kltyton.lumenfx.gpu.pipeline.LumenPolygonMode;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.IntBuffer;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.lwjgl.PointerBuffer;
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
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.opengl.GLCapabilities;

/**
 * Direct LWJGL OpenGL 3.3–4.6 implementation of {@link LumenRenderPass}.
 * Supports MRT, per-target blend state, UBO/texel/sampler bindings, instanced & indirect draws,
 * while restoring host GL state via {@link DirectGlStateGuard} on close.
 */
public final class DirectGlRenderPass implements LumenRenderPass {
    private final DirectGlDevice device;
    private final DirectGlStateGuard stateGuard;
    private final int vao;
    private final GLCapabilities caps;

    private @Nullable DirectGlCompiledPipeline activePipeline;
    private final @Nullable LumenGpuBufferSlice[] vertexBuffers = new LumenGpuBufferSlice[MAX_VERTEX_BUFFERS];
    private @Nullable LumenGpuBuffer indexBuffer;
    private LumenIndexType indexType = LumenIndexType.INT;
    private boolean vertexBindingsDirty = true;
    private boolean closed;

    DirectGlRenderPass(DirectGlDevice device, DirectGlStateGuard stateGuard, int vao) {
        this.device = device;
        this.stateGuard = stateGuard;
        this.vao = vao;
        this.caps = GL.getCapabilities();
        GL30C.glBindVertexArray(vao);
    }

    @Override
    public void setPipeline(LumenRenderPipeline pipeline) {
        DirectGlCompiledPipeline compiled = device.resolveCompiledPipeline(pipeline);
        this.activePipeline = compiled;
        this.vertexBindingsDirty = true;
        if (!compiled.isValid()) {
            return;
        }
        GL20C.glUseProgram(compiled.programId());
        applyPipelineState(pipeline);
    }

    private void applyPipelineState(LumenRenderPipeline pipeline) {
        if (pipeline.isCull()) GL11C.glEnable(GL11C.GL_CULL_FACE);
        else GL11C.glDisable(GL11C.GL_CULL_FACE);

        GL11C.glPolygonMode(GL11C.GL_FRONT_AND_BACK,
                pipeline.getPolygonMode() == LumenPolygonMode.WIREFRAME ? GL11C.GL_LINE : GL11C.GL_FILL);

        LumenDepthStencilState ds = pipeline.getDepthStencilState();
        if (ds == null) {
            GL11C.glDisable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthMask(false);
            GL11C.glDisable(GL11C.GL_POLYGON_OFFSET_FILL);
        } else {
            GL11C.glEnable(GL11C.GL_DEPTH_TEST);
            GL11C.glDepthFunc(toGlCompare(ds.depthTest()));
            GL11C.glDepthMask(ds.writeDepth());
            if (ds.depthBiasScaleFactor() != 0.0f || ds.depthBiasConstant() != 0.0f) {
                GL11C.glEnable(GL11C.GL_POLYGON_OFFSET_FILL);
                GL11C.glPolygonOffset(ds.depthBiasScaleFactor(), ds.depthBiasConstant());
            } else {
                GL11C.glDisable(GL11C.GL_POLYGON_OFFSET_FILL);
            }
        }

        LumenColorTargetState[] targets = pipeline.getColorTargetStates();
        boolean perTargetBlend = caps.OpenGL40 || caps.GL_ARB_draw_buffers_blend;
        if (targets.length == 0) {
            GL11C.glDisable(GL11C.GL_BLEND);
            GL11C.glColorMask(false, false, false, false);
        } else if (perTargetBlend && targets.length > 1) {
            for (int i = 0; i < targets.length; i++) {
                LumenColorTargetState t = targets[i];
                if (t == null) {
                    GL30C.glColorMaski(i, false, false, false, false);
                    GL30C.glDisablei(GL11C.GL_BLEND, i);
                    continue;
                }
                GL30C.glColorMaski(i, t.writeRed(), t.writeGreen(), t.writeBlue(), t.writeAlpha());
                if (t.blendFunction().isPresent()) {
                    LumenBlendFunction fn = t.blendFunction().get();
                    GL30C.glEnablei(GL11C.GL_BLEND, i);
                    GL40C.glBlendFuncSeparatei(i,
                            toGlBlendFactor(fn.color().sourceFactor()), resolveColorDst(fn),
                            toGlBlendFactor(fn.alpha().sourceFactor()), resolveAlphaDst(fn));
                    GL40C.glBlendEquationSeparatei(i, toGlBlendOp(fn.color().op()), toGlBlendOp(fn.alpha().op()));
                } else {
                    GL30C.glDisablei(GL11C.GL_BLEND, i);
                }
            }
        } else {
            LumenColorTargetState t = targets[0];
            if (t == null) {
                GL11C.glColorMask(false, false, false, false);
                GL11C.glDisable(GL11C.GL_BLEND);
            } else {
                GL11C.glColorMask(t.writeRed(), t.writeGreen(), t.writeBlue(), t.writeAlpha());
                if (t.blendFunction().isPresent()) {
                    LumenBlendFunction fn = t.blendFunction().get();
                    LumenBlendEquation c = fn.color();
                    LumenBlendEquation a = fn.alpha();
                    GL11C.glEnable(GL11C.GL_BLEND);
                    GL14C.glBlendFuncSeparate(
                            toGlBlendFactor(c.sourceFactor()), resolveColorDst(fn),
                            toGlBlendFactor(a.sourceFactor()), resolveAlphaDst(fn));
                    GL20C.glBlendEquationSeparate(toGlBlendOp(c.op()), toGlBlendOp(a.op()));
                } else {
                    GL11C.glDisable(GL11C.GL_BLEND);
                }
            }
        }
    }

    private static int resolveColorDst(LumenBlendFunction fn) {
        if (fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SCENE
                || fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SEPARATE) {
            return GL33C.GL_SRC1_COLOR;
        }
        return toGlBlendFactor(fn.color().destFactor());
    }

    private static int resolveAlphaDst(LumenBlendFunction fn) {
        if (fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SCENE) {
            return GL33C.GL_SRC1_ALPHA;
        }
        return toGlBlendFactor(fn.alpha().destFactor());
    }

    @Override
    public void bindTexture(String name, LumenGpuTextureView view, LumenGpuSampler sampler) {
        if (activePipeline == null || !activePipeline.isValid()) return;
        Integer unit = activePipeline.samplerUnit(name);
        if (unit == null) return;
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        int target = view.texture() instanceof DirectGlTexture glTex ? glTex.glTarget() : GL11C.GL_TEXTURE_2D;
        GL11C.glBindTexture(target, view.glHandle());
        GL33C.glBindSampler(unit, sampler.glHandle());
    }

    @Override
    public void setUniform(String name, LumenGpuBuffer buffer) {
        setUniform(name, buffer.slice());
    }

    @Override
    public void setUniform(String name, LumenGpuBufferSlice slice) {
        if (activePipeline == null || !activePipeline.isValid()) return;
        Integer uboSlot = activePipeline.uboSlot(name);
        if (uboSlot != null) {
            GL30C.glBindBufferRange(GL31C.GL_UNIFORM_BUFFER, uboSlot,
                    slice.buffer().glHandle(), slice.offset(), slice.length());
            return;
        }
        DirectGlCompiledPipeline.TexelBinding texel = activePipeline.texelBinding(name);
        if (texel != null && slice.buffer() instanceof DirectGlBuffer glBuf) {
            int tboTex = glBuf.getOrCreateTexelTexture(texel.glInternalFormat(), slice.offset(), slice.length());
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + texel.textureUnit());
            GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, tboTex);
            GL33C.glBindSampler(texel.textureUnit(), 0);
        }
    }

    @Override
    public void enableScissor(int x, int y, int width, int height) {
        GL11C.glEnable(GL11C.GL_SCISSOR_TEST);
        GL11C.glScissor(x, y, Math.max(0, width), Math.max(0, height));
    }

    @Override
    public void disableScissor() {
        GL11C.glDisable(GL11C.GL_SCISSOR_TEST);
    }

    @Override
    public void setVertexBuffer(int slot, LumenGpuBufferSlice slice) {
        if (slot < 0 || slot >= MAX_VERTEX_BUFFERS) return;
        vertexBuffers[slot] = slice;
        vertexBindingsDirty = true;
    }

    @Override
    public void setIndexBuffer(LumenGpuBuffer buffer, LumenIndexType type) {
        this.indexBuffer = buffer;
        this.indexType = type;
        GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, buffer.glHandle());
    }

    private boolean prepareDraw() {
        if (activePipeline == null || !activePipeline.isValid()) return false;
        if (!vertexBindingsDirty) return true;
        vertexBindingsDirty = false;
        List<DirectGlCompiledPipeline.VertexAttributeBinding> attrs = activePipeline.vertexAttributes();
        for (int i = 0; i < attrs.size(); i++) {
            DirectGlCompiledPipeline.VertexAttributeBinding attr = attrs.get(i);
            LumenGpuBufferSlice slice = vertexBuffers[attr.bufferSlot()];
            if (slice == null) {
                GL20C.glDisableVertexAttribArray(attr.location());
                continue;
            }
            GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, slice.buffer().glHandle());
            GL20C.glEnableVertexAttribArray(attr.location());
            long pointer = slice.offset() + attr.offset();
            LumenGpuFormat fmt = attr.format();
            if (isIntegerFormat(fmt)) {
                GL30C.glVertexAttribIPointer(attr.location(), fmt.componentCount(), fmt.glType(), attr.stride(), pointer);
            } else {
                boolean normalized = isNormalizedFormat(fmt);
                GL20C.glVertexAttribPointer(attr.location(), fmt.componentCount(), fmt.glType(), normalized, attr.stride(), pointer);
            }
            GL33C.glVertexAttribDivisor(attr.location(), attr.stepRate());
        }
        return true;
    }

    @Override
    public void draw(int firstVertex, int vertexCount, int firstInstance, int instanceCount) {
        if (!prepareDraw() || vertexCount <= 0 || instanceCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        if (firstInstance != 0 && (caps.OpenGL42 || caps.GL_ARB_base_instance)) {
            GL42C.glDrawArraysInstancedBaseInstance(mode, firstVertex, vertexCount, instanceCount, firstInstance);
        } else if (instanceCount > 1) {
            GL31C.glDrawArraysInstanced(mode, firstVertex, vertexCount, instanceCount);
        } else {
            GL11C.glDrawArrays(mode, firstVertex, vertexCount);
        }
    }

    @Override
    public void drawIndexed(int baseVertex, int firstIndex, int indexCount, int firstInstance, int instanceCount) {
        if (!prepareDraw() || indexBuffer == null || indexCount <= 0 || instanceCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int glIdxType = indexType == LumenIndexType.SHORT ? GL11C.GL_UNSIGNED_SHORT : GL11C.GL_UNSIGNED_INT;
        long byteOffset = (long) firstIndex * indexType.bytes;
        if (firstInstance != 0 && (caps.OpenGL42 || caps.GL_ARB_base_instance)) {
            GL42C.glDrawElementsInstancedBaseVertexBaseInstance(mode, indexCount, glIdxType,
                    byteOffset, instanceCount, baseVertex, firstInstance);
        } else if (baseVertex != 0) {
            GL32C.glDrawElementsInstancedBaseVertex(mode, indexCount, glIdxType, byteOffset, instanceCount, baseVertex);
        } else if (instanceCount > 1) {
            GL31C.glDrawElementsInstanced(mode, indexCount, glIdxType, byteOffset, instanceCount);
        } else {
            GL11C.glDrawElements(mode, indexCount, glIdxType, byteOffset);
        }
    }

    @Override
    public void drawIndirect(LumenGpuBufferSlice indirectArgs, int drawCount) {
        if (!prepareDraw() || drawCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int prev = GL11C.glGetInteger(GL40C.GL_DRAW_INDIRECT_BUFFER_BINDING);
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, indirectArgs.buffer().glHandle());
        try {
            if (drawCount > 1 && (caps.OpenGL43 || caps.GL_ARB_multi_draw_indirect)) {
                GL43C.glMultiDrawArraysIndirect(mode, indirectArgs.offset(), drawCount, 16);
            } else {
                for (int i = 0; i < drawCount; i++) {
                    GL40C.glDrawArraysIndirect(mode, indirectArgs.offset() + (long) i * 16L);
                }
            }
        } finally {
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, prev);
        }
    }

    @Override
    public void drawIndexedIndirect(LumenGpuBufferSlice indirectArgs, int drawCount) {
        if (!prepareDraw() || indexBuffer == null || drawCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int glIdxType = indexType == LumenIndexType.SHORT ? GL11C.GL_UNSIGNED_SHORT : GL11C.GL_UNSIGNED_INT;
        int prev = GL11C.glGetInteger(GL40C.GL_DRAW_INDIRECT_BUFFER_BINDING);
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, indirectArgs.buffer().glHandle());
        try {
            if (drawCount > 1 && (caps.OpenGL43 || caps.GL_ARB_multi_draw_indirect)) {
                GL43C.glMultiDrawElementsIndirect(mode, glIdxType, indirectArgs.offset(), drawCount, 20);
            } else {
                for (int i = 0; i < drawCount; i++) {
                    GL40C.glDrawElementsIndirect(mode, glIdxType, indirectArgs.offset() + (long) i * 20L);
                }
            }
        } finally {
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, prev);
        }
    }

    @Override
    public void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
        if (!prepareDraw() || drawCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        GL14C.glMultiDrawArrays(mode, firstVertices, vertexCounts);
    }

    @Override
    public void multiDrawIndexed(PointerBuffer indexByteOffsets, IntBuffer indexCounts, IntBuffer baseVertices, int drawCount) {
        if (!prepareDraw() || indexBuffer == null || drawCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int glIdxType = indexType == LumenIndexType.SHORT ? GL11C.GL_UNSIGNED_SHORT : GL11C.GL_UNSIGNED_INT;
        GL32C.glMultiDrawElementsBaseVertex(mode, indexCounts, glIdxType, indexByteOffsets, baseVertices);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (activePipeline != null) {
            List<DirectGlCompiledPipeline.VertexAttributeBinding> attrs = activePipeline.vertexAttributes();
            for (int i = 0; i < attrs.size(); i++) {
                GL20C.glDisableVertexAttribArray(attrs.get(i).location());
            }
        }
        stateGuard.close();
    }

    private static boolean isIntegerFormat(LumenGpuFormat fmt) {
        return switch (fmt.componentType()) {
            case UINT_8, SINT_8, UINT_16, SINT_16, UINT_32, SINT_32 -> true;
            default -> false;
        };
    }

    private static boolean isNormalizedFormat(LumenGpuFormat fmt) {
        return switch (fmt.componentType()) {
            case UNORM_8, SNORM_8, UNORM_16, SNORM_16 -> true;
            default -> false;
        };
    }

    private static int toGlTopology(LumenPrimitiveTopology t) {
        return switch (t) {
            case LINES, DEBUG_LINES -> GL11C.GL_LINES;
            case DEBUG_LINE_STRIP -> GL11C.GL_LINE_STRIP;
            case POINTS -> GL11C.GL_POINTS;
            case TRIANGLE_STRIP -> GL11C.GL_TRIANGLE_STRIP;
            case TRIANGLE_FAN -> GL11C.GL_TRIANGLE_FAN;
            case TRIANGLES, QUADS -> GL11C.GL_TRIANGLES;
        };
    }

    private static int toGlCompare(LumenCompareOp op) {
        return switch (op) {
            case ALWAYS_PASS -> GL11C.GL_ALWAYS;
            case LESS_THAN -> GL11C.GL_LESS;
            case LESS_THAN_OR_EQUAL -> GL11C.GL_LEQUAL;
            case EQUAL -> GL11C.GL_EQUAL;
            case NOT_EQUAL -> GL11C.GL_NOTEQUAL;
            case GREATER_THAN_OR_EQUAL -> GL11C.GL_GEQUAL;
            case GREATER_THAN -> GL11C.GL_GREATER;
            case NEVER_PASS -> GL11C.GL_NEVER;
        };
    }

    private static int toGlBlendFactor(LumenBlendFactor f) {
        return switch (f) {
            case ZERO -> GL11C.GL_ZERO;
            case ONE -> GL11C.GL_ONE;
            case SRC_COLOR -> GL11C.GL_SRC_COLOR;
            case ONE_MINUS_SRC_COLOR -> GL11C.GL_ONE_MINUS_SRC_COLOR;
            case DST_COLOR -> GL11C.GL_DST_COLOR;
            case ONE_MINUS_DST_COLOR -> GL11C.GL_ONE_MINUS_DST_COLOR;
            case SRC_ALPHA -> GL11C.GL_SRC_ALPHA;
            case ONE_MINUS_SRC_ALPHA -> GL11C.GL_ONE_MINUS_SRC_ALPHA;
            case DST_ALPHA -> GL11C.GL_DST_ALPHA;
            case ONE_MINUS_DST_ALPHA -> GL11C.GL_ONE_MINUS_DST_ALPHA;
            case CONSTANT_COLOR -> GL14C.GL_CONSTANT_COLOR;
            case ONE_MINUS_CONSTANT_COLOR -> GL14C.GL_ONE_MINUS_CONSTANT_COLOR;
            case CONSTANT_ALPHA -> GL14C.GL_CONSTANT_ALPHA;
            case ONE_MINUS_CONSTANT_ALPHA -> GL14C.GL_ONE_MINUS_CONSTANT_ALPHA;
            case SRC_ALPHA_SATURATE -> GL11C.GL_SRC_ALPHA_SATURATE;
        };
    }

    private static int toGlBlendOp(LumenBlendOp op) {
        return switch (op) {
            case ADD -> GL14C.GL_FUNC_ADD;
            case SUBTRACT -> GL14C.GL_FUNC_SUBTRACT;
            case REVERSE_SUBTRACT -> GL14C.GL_FUNC_REVERSE_SUBTRACT;
            case MIN -> GL14C.GL_MIN;
            case MAX -> GL14C.GL_MAX;
        };
    }
}
