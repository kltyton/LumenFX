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
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.IntBuffer;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.system.MemoryStack;

/**
 * Direct LWJGL OpenGL 3.2–4.6 implementation of {@link LumenRenderPass}.
 * Supports MRT, per-target blend state, UBO/texel/sampler bindings, instanced & indirect draws,
 * capability-gated Core/ARB/software-fallback dispatch for OpenGL 3.2 contexts,
 * and full host GL state restoration via {@link DirectGlStateGuard} on close.
 */
public final class DirectGlRenderPass implements LumenRenderPass {
    private final DirectGlDevice device;
    private final DirectGlStateGuard stateGuard;
    private final int vao;
    private final GLCapabilities caps;

    private record BoundTexture(LumenGpuTextureView view, LumenGpuSampler sampler) { }

    private @Nullable DirectGlCompiledPipeline activePipeline;
    private final @Nullable LumenGpuBufferSlice[] vertexBuffers = new LumenGpuBufferSlice[MAX_VERTEX_BUFFERS];
    private final Map<String, LumenGpuBufferSlice> boundUniforms = new HashMap<>();
    private final Map<String, BoundTexture> boundTextures = new HashMap<>();
    private @Nullable LumenGpuBuffer indexBuffer;
    private LumenIndexType indexType = LumenIndexType.INT;
    private boolean vertexBindingsDirty = true;
    private boolean uniformBindingsDirty = true;
    private boolean textureBindingsDirty = true;
    private boolean softwareInstancedAttrs;
    private int boundBaseInstance;
    private boolean closed;

    DirectGlRenderPass(DirectGlDevice device, DirectGlStateGuard stateGuard, int vao) {
        this.device = device;
        this.stateGuard = stateGuard;
        this.vao = vao;
        this.caps = GL.getCapabilities();
        GL30C.glBindVertexArray(vao);
        GL11C.glFrontFace(GL11C.GL_CCW);
        GL11C.glCullFace(GL11C.GL_BACK);
        GL11C.glDepthRange(0.0, 1.0);
        GL11C.glDisable(GL11C.GL_STENCIL_TEST);
        GL11C.glDisable(GL11C.GL_COLOR_LOGIC_OP);
        GL11C.glDisable(GL30C.GL_RASTERIZER_DISCARD);
        GL11C.glDisable(GL32C.GL_DEPTH_CLAMP);
        GL11C.glDisable(GL30C.GL_FRAMEBUFFER_SRGB);
    }

    @Override
    public void setPipeline(LumenRenderPipeline pipeline) {
        if (activePipeline != null) {
            disableActiveVertexAttributes(activePipeline);
        }
        DirectGlCompiledPipeline compiled = device.resolveCompiledPipeline(pipeline);
        this.activePipeline = compiled;
        this.vertexBindingsDirty = true;
        this.uniformBindingsDirty = true;
        this.textureBindingsDirty = true;
        this.softwareInstancedAttrs = false;
        this.boundBaseInstance = 0;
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
            boolean reversedZ = device.isHostDepthReversedZ() || isInternalReversedZDepthPass(pipeline);
            GL11C.glDepthFunc(toGlCompare(ds.depthTest(), reversedZ));
            GL11C.glDepthMask(ds.writeDepth());
            if (ds.depthBiasScaleFactor() != 0.0f || ds.depthBiasConstant() != 0.0f) {
                GL11C.glEnable(GL11C.GL_POLYGON_OFFSET_FILL);
                GL11C.glPolygonOffset(ds.depthBiasScaleFactor(), ds.depthBiasConstant());
            } else {
                GL11C.glDisable(GL11C.GL_POLYGON_OFFSET_FILL);
            }
        }

        LumenColorTargetState[] targets = pipeline.getColorTargetStates();
        boolean perTargetBlend = DirectGlDispatch.drawBuffersBlendRoute(caps) != DirectGlDispatch.Route.FALLBACK;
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
                    DirectGlDispatch.blendFuncSeparatei(caps, i,
                            toGlBlendFactor(fn.color().sourceFactor()), resolveColorDst(fn),
                            toGlBlendFactor(fn.alpha().sourceFactor()), resolveAlphaDst(fn));
                    DirectGlDispatch.blendEquationSeparatei(caps, i, toGlBlendOp(fn.color().op()), toGlBlendOp(fn.alpha().op()));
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

    private int resolveColorDst(LumenBlendFunction fn) {
        if (fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SCENE
                || fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SEPARATE) {
            return DirectGlDispatch.supportsDualSourceBlend(caps) ? GL33C.GL_SRC1_COLOR : GL11C.GL_ONE_MINUS_SRC_ALPHA;
        }
        return toGlBlendFactor(fn.color().destFactor());
    }

    private int resolveAlphaDst(LumenBlendFunction fn) {
        if (fn == com.kltyton.lumenfx.client.render.material.blend.ParticleDualSourceBlend.SCENE) {
            return DirectGlDispatch.supportsDualSourceBlend(caps) ? GL33C.GL_SRC1_ALPHA : GL11C.GL_ONE_MINUS_SRC_ALPHA;
        }
        return toGlBlendFactor(fn.alpha().destFactor());
    }

    @Override
    public void bindTexture(String name, LumenGpuTextureView view, LumenGpuSampler sampler) {
        BoundTexture prev = boundTextures.get(name);
        if (prev != null && prev.view() == view && prev.sampler() == sampler) return;
        boundTextures.put(name, new BoundTexture(view, sampler));
        textureBindingsDirty = true;
    }

    @Override
    public void setUniform(String name, LumenGpuBuffer buffer) {
        setUniform(name, buffer.slice());
    }

    @Override
    public void setUniform(String name, LumenGpuBufferSlice slice) {
        LumenGpuBufferSlice prev = boundUniforms.get(name);
        if (sameSlice(prev, slice)) return;
        boundUniforms.put(name, slice);
        uniformBindingsDirty = true;
    }

    private static boolean sameSlice(@Nullable LumenGpuBufferSlice a, @Nullable LumenGpuBufferSlice b) {
        if (a == b) return true;
        if (a == null || b == null) return false;
        return a.buffer() == b.buffer() && a.offset() == b.offset() && a.length() == b.length();
    }

    private void applyUniformBindings(DirectGlCompiledPipeline compiled) {
        for (Map.Entry<String, Integer> entry : compiled.uboBindings().entrySet()) {
            LumenGpuBufferSlice slice = boundUniforms.get(entry.getKey());
            if (slice == null) continue;
            int uboSlot = entry.getValue();
            stateGuard.saveUboSlot(uboSlot);
            GL30C.glBindBufferRange(GL31C.GL_UNIFORM_BUFFER, uboSlot,
                    slice.buffer().glHandle(), slice.offset(), slice.length());
        }
        for (Map.Entry<String, DirectGlCompiledPipeline.TexelBinding> entry : compiled.texelBindings().entrySet()) {
            LumenGpuBufferSlice slice = boundUniforms.get(entry.getKey());
            if (slice == null || !(slice.buffer() instanceof DirectGlBuffer glBuf)) continue;
            DirectGlCompiledPipeline.TexelBinding texel = entry.getValue();
            int tboTex = glBuf.getOrCreateTexelTexture(texel.glInternalFormat(), slice.offset(), slice.length());
            int unit = texel.textureUnit();
            stateGuard.saveTextureUnit(unit);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            GL11C.glBindTexture(GL31C.GL_TEXTURE_BUFFER, tboTex);
            if (DirectGlDispatch.samplerObjectsRoute(caps) != DirectGlDispatch.Route.FALLBACK) {
                DirectGlDispatch.bindSampler(caps, unit, 0);
            }
        }
    }

    private void applyTextureBindings(DirectGlCompiledPipeline compiled) {
        for (Map.Entry<String, Integer> entry : compiled.samplerUnits().entrySet()) {
            BoundTexture bound = boundTextures.get(entry.getKey());
            if (bound == null) continue;
            int unit = entry.getValue();
            LumenGpuTextureView view = bound.view();
            LumenGpuSampler sampler = bound.sampler();
            stateGuard.saveTextureUnit(unit);
            GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
            int target = view.texture() instanceof DirectGlTexture glTex ? glTex.glTarget() : GL11C.GL_TEXTURE_2D;
            GL11C.glBindTexture(target, view.glHandle());
            int effectiveMips = Math.min(view.mipLevels(), view.texture().getMipLevels());
            if (DirectGlDispatch.samplerObjectsRoute(caps) != DirectGlDispatch.Route.FALLBACK) {
                int samplerHandle = sampler instanceof DirectGlSampler glSampler
                        ? glSampler.glHandleForMipLevels(effectiveMips, caps)
                        : sampler.glHandle();
                DirectGlDispatch.bindSampler(caps, unit, samplerHandle);
            } else if (sampler instanceof DirectGlSampler glSampler) {
                glSampler.applyToBoundTexture(target, caps, effectiveMips);
            }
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
    public void setVertexBuffer(int slot, @Nullable LumenGpuBufferSlice slice) {
        if (slot < 0 || slot >= MAX_VERTEX_BUFFERS) return;
        if (sameSlice(vertexBuffers[slot], slice)) return;
        vertexBuffers[slot] = slice;
        vertexBindingsDirty = true;
    }

    @Override
    public void setIndexBuffer(LumenGpuBuffer buffer, LumenIndexType type) {
        if (this.indexBuffer == buffer && this.indexType == type) return;
        this.indexBuffer = buffer;
        this.indexType = type;
        GL15C.glBindBuffer(GL15C.GL_ELEMENT_ARRAY_BUFFER, buffer.glHandle());
    }

    private boolean prepareDraw(int emulatedBaseInstance) {
        if (activePipeline == null || !activePipeline.isValid()) return false;
        if (uniformBindingsDirty) {
            uniformBindingsDirty = false;
            applyUniformBindings(activePipeline);
        }
        if (textureBindingsDirty) {
            textureBindingsDirty = false;
            applyTextureBindings(activePipeline);
        }
        if (!vertexBindingsDirty && boundBaseInstance == emulatedBaseInstance) return true;
        vertexBindingsDirty = false;
        boundBaseInstance = emulatedBaseInstance;
        softwareInstancedAttrs = false;
        List<DirectGlCompiledPipeline.VertexAttributeBinding> attrs = activePipeline.vertexAttributes();
        for (int i = 0; i < attrs.size(); i++) {
            DirectGlCompiledPipeline.VertexAttributeBinding attr = attrs.get(i);
            LumenGpuBufferSlice slice = vertexBuffers[attr.bufferSlot()];
            if (slice == null) {
                GL20C.glDisableVertexAttribArray(attr.location());
                continue;
            }
            if (attr.stepRate() > 0 && DirectGlDispatch.instancedArraysRoute(caps) == DirectGlDispatch.Route.FALLBACK) {
                GL20C.glDisableVertexAttribArray(attr.location());
                softwareInstancedAttrs = true;
                continue;
            }
            GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, slice.buffer().glHandle());
            GL20C.glEnableVertexAttribArray(attr.location());
            long instanceOffsetBytes = (attr.stepRate() > 0 && emulatedBaseInstance != 0)
                    ? (long) (emulatedBaseInstance / attr.stepRate()) * attr.stride()
                    : 0L;
            long pointer = slice.offset() + instanceOffsetBytes + attr.offset();
            LumenGpuFormat fmt = attr.format();
            if (isIntegerFormat(fmt)) {
                GL30C.glVertexAttribIPointer(attr.location(), fmt.componentCount(), fmt.glType(), attr.stride(), pointer);
            } else {
                boolean normalized = isNormalizedFormat(fmt);
                GL20C.glVertexAttribPointer(attr.location(), fmt.componentCount(), fmt.glType(), normalized, attr.stride(), pointer);
            }
            DirectGlDispatch.vertexAttribDivisor(caps, attr.location(), attr.stepRate());
        }
        return true;
    }

    @Override
    public void draw(int vertexCount, int instanceCount, int firstVertex, int firstInstance) {
        if (vertexCount <= 0 || instanceCount <= 0) return;
        boolean hwBaseInstance = DirectGlDispatch.baseInstanceRoute(caps) != DirectGlDispatch.Route.FALLBACK;
        int emulatedBase = (!hwBaseInstance && firstInstance != 0) ? firstInstance : 0;
        if (!prepareDraw(emulatedBase)) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        if (softwareInstancedAttrs) {
            drawArraysSoftwareInstanced(mode, firstVertex, vertexCount, firstInstance, instanceCount);
            return;
        }
        if (firstInstance != 0 && hwBaseInstance) {
            DirectGlDispatch.drawArraysInstancedBaseInstance(caps, mode, firstVertex, vertexCount, instanceCount, firstInstance);
        } else if (instanceCount > 1) {
            GL31C.glDrawArraysInstanced(mode, firstVertex, vertexCount, instanceCount);
        } else {
            GL11C.glDrawArrays(mode, firstVertex, vertexCount);
        }
    }

    @Override
    public void drawIndexed(int indexCount, int instanceCount, int firstIndex, int baseVertex, int firstInstance) {
        if (indexBuffer == null || indexCount <= 0 || instanceCount <= 0) return;
        boolean hwBaseInstance = DirectGlDispatch.baseInstanceRoute(caps) != DirectGlDispatch.Route.FALLBACK;
        int emulatedBase = (!hwBaseInstance && firstInstance != 0) ? firstInstance : 0;
        if (!prepareDraw(emulatedBase)) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int glIdxType = indexType == LumenIndexType.SHORT ? GL11C.GL_UNSIGNED_SHORT : GL11C.GL_UNSIGNED_INT;
        long byteOffset = (long) firstIndex * indexType.bytes;
        if (softwareInstancedAttrs) {
            drawElementsSoftwareInstanced(mode, indexCount, glIdxType, byteOffset, baseVertex, firstInstance, instanceCount);
            return;
        }
        if (firstInstance != 0 && hwBaseInstance) {
            DirectGlDispatch.drawElementsInstancedBaseVertexBaseInstance(caps, mode, indexCount, glIdxType,
                    byteOffset, instanceCount, baseVertex, firstInstance);
        } else if (baseVertex != 0) {
            GL32C.glDrawElementsInstancedBaseVertex(mode, indexCount, glIdxType, byteOffset, instanceCount, baseVertex);
        } else if (instanceCount > 1) {
            GL31C.glDrawElementsInstanced(mode, indexCount, glIdxType, byteOffset, instanceCount);
        } else {
            GL11C.glDrawElements(mode, indexCount, glIdxType, byteOffset);
        }
    }

    /** Bare OpenGL 3.2 fallback when neither core GL 3.3 nor {@code GL_ARB_instanced_arrays} exists. */
    private void drawArraysSoftwareInstanced(int mode, int firstVertex, int vertexCount, int firstInstance, int instanceCount) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer scratch = stack.malloc(16).order(ByteOrder.nativeOrder());
            for (int inst = 0; inst < instanceCount; inst++) {
                applySoftwareInstancedAttributes(firstInstance + inst, scratch);
                GL11C.glDrawArrays(mode, firstVertex, vertexCount);
            }
        }
    }

    private void drawElementsSoftwareInstanced(int mode, int indexCount, int glIdxType, long byteOffset,
                                               int baseVertex, int firstInstance, int instanceCount) {
        try (MemoryStack stack = MemoryStack.stackPush()) {
            ByteBuffer scratch = stack.malloc(16).order(ByteOrder.nativeOrder());
            for (int inst = 0; inst < instanceCount; inst++) {
                applySoftwareInstancedAttributes(firstInstance + inst, scratch);
                if (baseVertex != 0) {
                    GL32C.glDrawElementsBaseVertex(mode, indexCount, glIdxType, byteOffset, baseVertex);
                } else {
                    GL11C.glDrawElements(mode, indexCount, glIdxType, byteOffset);
                }
            }
        }
    }

    private void applySoftwareInstancedAttributes(int instanceIndex, ByteBuffer scratch) {
        List<DirectGlCompiledPipeline.VertexAttributeBinding> attrs = activePipeline.vertexAttributes();
        for (int i = 0; i < attrs.size(); i++) {
            DirectGlCompiledPipeline.VertexAttributeBinding attr = attrs.get(i);
            if (attr.stepRate() <= 0) continue;
            LumenGpuBufferSlice slice = vertexBuffers[attr.bufferSlot()];
            if (slice == null) continue;
            LumenGpuFormat fmt = attr.format();
            int byteSize = fmt.blockSize();
            if (byteSize <= 0 || byteSize > 16) continue;
            long byteOffset = slice.offset() + (long) (instanceIndex / attr.stepRate()) * attr.stride() + attr.offset();
            scratch.clear().limit(byteSize);
            GL15C.glBindBuffer(GL15C.GL_ARRAY_BUFFER, slice.buffer().glHandle());
            GL15C.glGetBufferSubData(GL15C.GL_ARRAY_BUFFER, byteOffset, scratch);
            int comps = fmt.componentCount();
            if (isIntegerFormat(fmt)) {
                int x = readIntComp(scratch, fmt, 0);
                int y = comps > 1 ? readIntComp(scratch, fmt, 1) : 0;
                int z = comps > 2 ? readIntComp(scratch, fmt, 2) : 0;
                int w = comps > 3 ? readIntComp(scratch, fmt, 3) : 1;
                if (isUnsignedIntFormat(fmt)) {
                    GL30C.glVertexAttribI4ui(attr.location(), x, y, z, w);
                } else {
                    GL30C.glVertexAttribI4i(attr.location(), x, y, z, w);
                }
            } else {
                float x = readFloatComp(scratch, fmt, 0);
                float y = comps > 1 ? readFloatComp(scratch, fmt, 1) : 0f;
                float z = comps > 2 ? readFloatComp(scratch, fmt, 2) : 0f;
                float w = comps > 3 ? readFloatComp(scratch, fmt, 3) : 1f;
                GL20C.glVertexAttrib4f(attr.location(), x, y, z, w);
            }
        }
    }

    private static int readIntComp(ByteBuffer buf, LumenGpuFormat fmt, int idx) {
        return switch (fmt.componentType()) {
            case UINT_8 -> buf.get(idx) & 0xFF;
            case SINT_8 -> buf.get(idx);
            case UINT_16 -> buf.getShort(idx * 2) & 0xFFFF;
            case SINT_16 -> buf.getShort(idx * 2);
            case UINT_32, SINT_32 -> buf.getInt(idx * 4);
            default -> 0;
        };
    }

    private static boolean isUnsignedIntFormat(LumenGpuFormat fmt) {
        return switch (fmt.componentType()) {
            case UINT_8, UINT_16, UINT_32 -> true;
            default -> false;
        };
    }

    private static float readFloatComp(ByteBuffer buf, LumenGpuFormat fmt, int idx) {
        return switch (fmt.componentType()) {
            case UNORM_8 -> (buf.get(idx) & 0xFF) / 255.0f;
            case SNORM_8 -> Math.max(-1.0f, buf.get(idx) / 127.0f);
            case UNORM_16 -> (buf.getShort(idx * 2) & 0xFFFF) / 65535.0f;
            case SNORM_16 -> Math.max(-1.0f, buf.getShort(idx * 2) / 32767.0f);
            case FLOAT_32 -> buf.getFloat(idx * 4);
            default -> 0.0f;
        };
    }

    @Override
    public void drawIndirect(LumenGpuBufferSlice indirectArgs, int drawCount) {
        if (drawCount <= 0) return;
        if (DirectGlDispatch.drawIndirectRoute(caps) == DirectGlDispatch.Route.FALLBACK) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer cmds = stack.malloc(drawCount * 16).order(ByteOrder.nativeOrder());
                int prev = GL11C.glGetInteger(GL31C.GL_COPY_READ_BUFFER);
                GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, indirectArgs.buffer().glHandle());
                GL15C.glGetBufferSubData(GL31C.GL_COPY_READ_BUFFER, indirectArgs.offset(), cmds);
                GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, prev);
                for (int i = 0; i < drawCount; i++) {
                    int base = i * 16;
                    int count = cmds.getInt(base);
                    int instanceCount = cmds.getInt(base + 4);
                    int first = cmds.getInt(base + 8);
                    int baseInstance = cmds.getInt(base + 12);
                    draw(count, instanceCount, first, baseInstance);
                }
            }
            return;
        }
        if (!prepareDraw(0)) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int prev = GL11C.glGetInteger(GL40C.GL_DRAW_INDIRECT_BUFFER_BINDING);
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, indirectArgs.buffer().glHandle());
        try {
            if (drawCount > 1 && DirectGlDispatch.multiDrawIndirectRoute(caps) != DirectGlDispatch.Route.FALLBACK) {
                DirectGlDispatch.multiDrawArraysIndirect(caps, mode, indirectArgs.offset(), drawCount, 16);
            } else {
                for (int i = 0; i < drawCount; i++) {
                    DirectGlDispatch.drawArraysIndirect(caps, mode, indirectArgs.offset() + (long) i * 16L);
                }
            }
        } finally {
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, prev);
        }
    }

    @Override
    public void drawIndexedIndirect(LumenGpuBufferSlice indirectArgs, int drawCount) {
        if (indexBuffer == null || drawCount <= 0) return;
        if (DirectGlDispatch.drawIndirectRoute(caps) == DirectGlDispatch.Route.FALLBACK) {
            try (MemoryStack stack = MemoryStack.stackPush()) {
                ByteBuffer cmds = stack.malloc(drawCount * 20).order(ByteOrder.nativeOrder());
                int prev = GL11C.glGetInteger(GL31C.GL_COPY_READ_BUFFER);
                GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, indirectArgs.buffer().glHandle());
                GL15C.glGetBufferSubData(GL31C.GL_COPY_READ_BUFFER, indirectArgs.offset(), cmds);
                GL15C.glBindBuffer(GL31C.GL_COPY_READ_BUFFER, prev);
                for (int i = 0; i < drawCount; i++) {
                    int base = i * 20;
                    int count = cmds.getInt(base);
                    int instanceCount = cmds.getInt(base + 4);
                    int firstIndex = cmds.getInt(base + 8);
                    int baseVertex = cmds.getInt(base + 12);
                    int baseInstance = cmds.getInt(base + 16);
                    drawIndexed(count, instanceCount, firstIndex, baseVertex, baseInstance);
                }
            }
            return;
        }
        if (!prepareDraw(0)) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int glIdxType = indexType == LumenIndexType.SHORT ? GL11C.GL_UNSIGNED_SHORT : GL11C.GL_UNSIGNED_INT;
        int prev = GL11C.glGetInteger(GL40C.GL_DRAW_INDIRECT_BUFFER_BINDING);
        GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, indirectArgs.buffer().glHandle());
        try {
            if (drawCount > 1 && DirectGlDispatch.multiDrawIndirectRoute(caps) != DirectGlDispatch.Route.FALLBACK) {
                DirectGlDispatch.multiDrawElementsIndirect(caps, mode, glIdxType, indirectArgs.offset(), drawCount, 20);
            } else {
                for (int i = 0; i < drawCount; i++) {
                    DirectGlDispatch.drawElementsIndirect(caps, mode, glIdxType, indirectArgs.offset() + (long) i * 20L);
                }
            }
        } finally {
            GL15C.glBindBuffer(GL40C.GL_DRAW_INDIRECT_BUFFER, prev);
        }
    }

    @Override
    public void multiDraw(IntBuffer firstVertices, IntBuffer vertexCounts, int drawCount) {
        if (!prepareDraw(0) || drawCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        GL14C.glMultiDrawArrays(mode, firstVertices, vertexCounts);
    }

    @Override
    public void multiDrawIndexed(PointerBuffer indexByteOffsets, IntBuffer indexCounts, IntBuffer baseVertices, int drawCount) {
        if (!prepareDraw(0) || indexBuffer == null || drawCount <= 0) return;
        int mode = toGlTopology(activePipeline.pipeline().getPrimitiveTopology());
        int glIdxType = indexType == LumenIndexType.SHORT ? GL11C.GL_UNSIGNED_SHORT : GL11C.GL_UNSIGNED_INT;
        GL32C.glMultiDrawElementsBaseVertex(mode, indexCounts, glIdxType, indexByteOffsets, baseVertices);
    }

    private void disableActiveVertexAttributes(DirectGlCompiledPipeline compiled) {
        List<DirectGlCompiledPipeline.VertexAttributeBinding> attrs = compiled.vertexAttributes();
        for (int i = 0; i < attrs.size(); i++) {
            DirectGlCompiledPipeline.VertexAttributeBinding attr = attrs.get(i);
            GL20C.glDisableVertexAttribArray(attr.location());
            if (attr.stepRate() != 0) {
                DirectGlDispatch.vertexAttribDivisor(caps, attr.location(), 0);
            }
        }
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (activePipeline != null) {
            disableActiveVertexAttributes(activePipeline);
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

    private static boolean isInternalReversedZDepthPass(LumenRenderPipeline pipeline) {
        String path = pipeline.getLocation().getPath();
        return path.contains("point_shadow") || path.contains("world_shadow")
                || path.contains("directional_shadow") || path.contains("nanite_");
    }

    static int toGlCompare(LumenCompareOp op, boolean reversedZ) {
        if (!reversedZ) {
            return switch (op) {
                case ALWAYS_PASS -> GL11C.GL_ALWAYS;
                case LESS_THAN -> GL11C.GL_GREATER;
                case LESS_THAN_OR_EQUAL -> GL11C.GL_GEQUAL;
                case EQUAL -> GL11C.GL_EQUAL;
                case NOT_EQUAL -> GL11C.GL_NOTEQUAL;
                case GREATER_THAN_OR_EQUAL -> GL11C.GL_LEQUAL;
                case GREATER_THAN -> GL11C.GL_LESS;
                case NEVER_PASS -> GL11C.GL_NEVER;
            };
        }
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
