package com.kltyton.lumenfx.client.render.temporal.geometry;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.render.motion.shader.MotionShaderLayout;
import com.kltyton.lumenfx.effect.render.MaterialDepth;
import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BiConsumer;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import java.util.function.Supplier;

/**
 * Pure OpenGL 3.3 / baseline-Vulkan exact per-primitive translucent depth & velocity replay engine.
 *
 * <p>Requires only GLSL {@code #version 330}, zero SSBOs, zero {@code gl_PrimitiveID}, and zero
 * {@code geometryShader} capability, with O(1) screen-sized scratch targets that cannot overflow.
 * Used automatically on OpenGL 3.3–4.2 contexts, Vulkan devices lacking {@code fragmentStoresAndAtomics}
 * or {@code geometryShader}, or as the extreme {@code 1x1} overflow fallback of {@link TranslucentMotionReplayLog}.
 */
public final class TranslucentMotionStepReplay implements AutoCloseable {
    private static final String STEP_MERGE_UNIFORM = "LfxMotionStepMerge";
    private static final int UNIFORM_BYTES = 16;
    private static final Vector4f CLEAR_ZERO = new Vector4f(0.0f, 0.0f, 0.0f, 0.0f);
    private static final Vector4f CLEAR_EMPTY_COVERAGE = new Vector4f(0.0f, -1.0f, 0.0f, 0.0f);

    private @Nullable LumenGpuTexture colorReplayTexture;
    private @Nullable LumenGpuTextureView colorReplayView;
    private @Nullable LumenGpuTexture stepPreColorTexture;
    private @Nullable LumenGpuTextureView stepPreColorView;
    private @Nullable LumenGpuTexture stepPreviousNdcTexture;
    private @Nullable LumenGpuTextureView stepPreviousNdcView;
    private @Nullable LumenGpuTexture stepDepthCoverageTexture;
    private @Nullable LumenGpuTextureView stepDepthCoverageView;
    private @Nullable LumenGpuBuffer stepBaseUniformBuffer;
    private @Nullable LumenGpuBuffer stepMergeUniformBuffer;
    private @Nullable LumenRenderPipeline stepMergePipeline;

    /** Seeds the writable color-replay depth target from the pre-color depth snapshot before a group. */
    public void beginGroup(LumenCommandEncoder encoder, LumenGpuTexture preColorTexture, int width, int height) {
        LumenGpu.assertOnRenderThread();
        ensureTargets(preColorTexture, width, height);
        encoder.copyTextureToTexture(preColorTexture, Objects.requireNonNull(colorReplayTexture),
                0, 0, 0, 0, 0, width, height);
    }

    /**
     * Executes one non-self-overlapping primitive step against {@code colorReplayDepth} and merges the exact
     * per-fragment transition into {@code (targets.previousNdc, targets.depthCoverage, motionDepth)}.
     */
    public void runPrimitiveStep(LumenCommandEncoder encoder, LumenRenderTarget scene,
                                 GeometryMotionRenderer.CoverageTargets targets,
                                 LumenGpuTextureView motionDepth,
                                 Supplier<@Nullable LumenGpuTextureView> snapshotExistingMotionDepth,
                                 MaterialDepth.Compare compare, boolean writesColorDepth,
                                 int instanceBase, int indirectOffsetUints, boolean indirectGuard,
                                 @Nullable LumenScissorState scissor,
                                 BiConsumer<LumenRenderPass, LumenGpuBufferSlice> drawPrimitive) {
        LumenGpu.assertOnRenderThread();
        int width = targets.width();
        int height = targets.height();
        encoder.copyTextureToTexture(Objects.requireNonNull(colorReplayTexture),
                Objects.requireNonNull(stepPreColorTexture), 0, 0, 0, 0, 0, width, height);
        encoder.clearColorTexture(Objects.requireNonNull(stepPreviousNdcTexture), CLEAR_ZERO);
        encoder.clearColorTexture(Objects.requireNonNull(stepDepthCoverageTexture), CLEAR_EMPTY_COVERAGE);

        try (var stack = MemoryStack.stackPush()) {
            ByteBuffer baseData = stack.malloc(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
            baseData.putInt(0, instanceBase);
            baseData.putInt(4, indirectOffsetUints);
            baseData.putInt(8, indirectGuard ? 1 : 0);
            baseData.putInt(12, 0);
            encoder.writeToBuffer(Objects.requireNonNull(stepBaseUniformBuffer).slice(0, UNIFORM_BYTES), baseData);

            ByteBuffer mergeData = stack.malloc(UNIFORM_BYTES).order(ByteOrder.nativeOrder());
            mergeData.putInt(0, TranslucentMotionLogLayout.compareCode(compare));
            mergeData.putInt(4, writesColorDepth ? 1 : 0);
            mergeData.putInt(8, 0);
            mergeData.putInt(12, 0);
            encoder.writeToBuffer(Objects.requireNonNull(stepMergeUniformBuffer).slice(0, UNIFORM_BYTES), mergeData);
        }

        var stepDescriptor = LumenRenderPassDescriptor.create(() -> "LumenFX translucent step capture")
                .withColorAttachment(Objects.requireNonNull(stepPreviousNdcView))
                .withColorAttachment(Objects.requireNonNull(stepDepthCoverageView))
                .withDepthAttachment(Objects.requireNonNull(colorReplayView))
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, width, height));
        try (var pass = openPass(encoder, stepDescriptor, scissor)) {
            drawPrimitive.accept(pass, stepBaseUniformBuffer.slice(0, UNIFORM_BYTES));
        }

        LumenGpuTextureView existingMotionView = snapshotExistingMotionDepth.get();
        if (existingMotionView == null) return;
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        var mergeDescriptor = LumenRenderPassDescriptor.create(() -> "LumenFX translucent step merge")
                .withColorAttachment(targets.previousNdc())
                .withColorAttachment(targets.depthCoverage())
                .withDepthAttachment(motionDepth)
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, width, height));
        try (var pass = openPass(encoder, mergeDescriptor, scissor)) {
            pass.setPipeline(stepMergePipeline());
            pass.setUniform(STEP_MERGE_UNIFORM, stepMergeUniformBuffer.slice(0, UNIFORM_BYTES));
            pass.bindTexture("StepPreColorDepthSampler", Objects.requireNonNull(stepPreColorView), sampler);
            pass.bindTexture("ColorReplayDepthSampler", Objects.requireNonNull(colorReplayView), sampler);
            pass.bindTexture("ExistingMotionDepthSampler", existingMotionView, sampler);
            pass.bindTexture("StepPreviousNdcSampler", Objects.requireNonNull(stepPreviousNdcView), sampler);
            pass.bindTexture("StepDepthCoverageSampler", Objects.requireNonNull(stepDepthCoverageView), sampler);
            pass.draw(3, 1, 0, 0);
        }
    }

    private static LumenRenderPass openPass(LumenCommandEncoder encoder, LumenRenderPassDescriptor descriptor,
                                       @Nullable LumenScissorState scissor) {
        return scissor != null
                ? LumenFramePipeline.beginPass(encoder, descriptor, scissor)
                : encoder.createRenderPass(descriptor);
    }

    private void ensureTargets(LumenGpuTexture preColorTexture, int width, int height) {
        var device = LumenGpu.getDevice();
        var depthFormat = preColorTexture.getFormat();
        if (colorReplayTexture == null
                || colorReplayTexture.getWidth(0) != width
                || colorReplayTexture.getHeight(0) != height
                || colorReplayTexture.getFormat() != depthFormat) {
            closeDepthTargets();
            colorReplayTexture = device.createTexture("LumenFX translucent step color-replay depth",
                    LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_COPY_SRC
                            | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING,
                    depthFormat, width, height, 1, 1);
            try {
                colorReplayView = device.createTextureView(colorReplayTexture);
                stepPreColorTexture = device.createTexture("LumenFX translucent step pre-color depth",
                        LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_TEXTURE_BINDING,
                        depthFormat, width, height, 1, 1);
                stepPreColorView = device.createTextureView(stepPreColorTexture);
            } catch (RuntimeException | Error error) {
                closeDepthTargets();
                throw error;
            }
        }
        if (stepPreviousNdcTexture == null
                || stepPreviousNdcTexture.getWidth(0) != width
                || stepPreviousNdcTexture.getHeight(0) != height) {
            closeColorTargets();
            int usage = LumenGpuTexture.USAGE_COPY_DST | LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING;
            stepPreviousNdcTexture = device.createTexture("LumenFX translucent step previous NDC",
                    usage, MotionShaderLayout.MOTION_CLIP_FORMAT, width, height, 1, 1);
            try {
                stepPreviousNdcView = device.createTextureView(stepPreviousNdcTexture);
                stepDepthCoverageTexture = device.createTexture("LumenFX translucent step depth coverage",
                        usage, MotionShaderLayout.MOTION_DEPTH_FORMAT, width, height, 1, 1);
                stepDepthCoverageView = device.createTextureView(stepDepthCoverageTexture);
            } catch (RuntimeException | Error error) {
                closeColorTargets();
                throw error;
            }
        }
        if (stepBaseUniformBuffer == null) {
            stepBaseUniformBuffer = device.createBuffer(() -> "LumenFX translucent step instance base",
                    LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_COPY_DST, UNIFORM_BYTES);
        }
        if (stepMergeUniformBuffer == null) {
            stepMergeUniformBuffer = device.createBuffer(() -> "LumenFX translucent step merge info",
                    LumenGpuBuffer.USAGE_UNIFORM | LumenGpuBuffer.USAGE_COPY_DST, UNIFORM_BYTES);
        }
    }

    private LumenRenderPipeline stepMergePipeline() {
        if (stepMergePipeline != null) return stepMergePipeline;
        var bindings = LumenBindGroupLayout.builder()
                .withUniform(STEP_MERGE_UNIFORM, LumenUniformType.UNIFORM_BUFFER)
                .withSampler("StepPreColorDepthSampler")
                .withSampler("ColorReplayDepthSampler")
                .withSampler("ExistingMotionDepthSampler")
                .withSampler("StepPreviousNdcSampler")
                .withSampler("StepDepthCoverageSampler");
        stepMergePipeline = LumenRenderPipeline.builder()
                .withLocation(LumenFx.id("pipeline/temporal/translucent_motion_step_merge"))
                .withVertexShader(LumenFx.id("post/fullscreen"))
                .withFragmentShader(LumenFx.id("temporal/translucent_motion_step_merge"))
                .withCull(false)
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.ALWAYS_PASS, true))
                .withColorTargetState(0, new LumenColorTargetState(Optional.empty(),
                        MotionShaderLayout.MOTION_CLIP_FORMAT, LumenColorTargetState.WRITE_ALL))
                .withColorTargetState(1, new LumenColorTargetState(Optional.empty(),
                        MotionShaderLayout.MOTION_DEPTH_FORMAT,
                        LumenColorTargetState.WRITE_RED | LumenColorTargetState.WRITE_GREEN))
                .withBindGroupLayout(bindings.build())
                .build();
        return stepMergePipeline;
    }

    private void closeDepthTargets() {
        if (colorReplayView != null) { colorReplayView.close(); colorReplayView = null; }
        if (colorReplayTexture != null) { colorReplayTexture.close(); colorReplayTexture = null; }
        if (stepPreColorView != null) { stepPreColorView.close(); stepPreColorView = null; }
        if (stepPreColorTexture != null) { stepPreColorTexture.close(); stepPreColorTexture = null; }
    }

    private void closeColorTargets() {
        if (stepPreviousNdcView != null) { stepPreviousNdcView.close(); stepPreviousNdcView = null; }
        if (stepPreviousNdcTexture != null) { stepPreviousNdcTexture.close(); stepPreviousNdcTexture = null; }
        if (stepDepthCoverageView != null) { stepDepthCoverageView.close(); stepDepthCoverageView = null; }
        if (stepDepthCoverageTexture != null) { stepDepthCoverageTexture.close(); stepDepthCoverageTexture = null; }
    }

    @Override public void close() {
        closeDepthTargets();
        closeColorTargets();
        if (stepBaseUniformBuffer != null) { stepBaseUniformBuffer.close(); stepBaseUniformBuffer = null; }
        if (stepMergeUniformBuffer != null) { stepMergeUniformBuffer.close(); stepMergeUniformBuffer = null; }
        stepMergePipeline = null;
    }

    /**
     * Pure Java reference of one primitive step ({@code colorReplayDepth} hardware test +
     * {@code translucent_motion_step_merge.fsh}), proving bit-for-bit parity with {@link TranslucentMotionReplayLog#resolvePixel}.
     */
    public static TranslucentMotionReplayLog.PixelState applyPrimitiveStep(
            TranslucentMotionReplayLog.PixelState current,
            float fragDepth, MaterialDepth.Compare compare,
            boolean writesColorDepth, boolean velocityEligible,
            float currentClipDepth,
            float prevNdcX, float prevNdcY, float prevNdcZ, float prevNdcW) {
        int compareCode = TranslucentMotionLogLayout.compareCode(compare);
        float oldC = current.colorDepth();
        if (!TranslucentMotionReplayLog.depthTest(compareCode, fragDepth, oldC)) {
            return current;
        }
        float newC = writesColorDepth ? fragDepth : oldC;
        float motionDepth = current.motionDepth();
        if (velocityEligible) {
            if (!TranslucentMotionReplayLog.depthTest(compareCode, fragDepth, motionDepth)) {
                return new TranslucentMotionReplayLog.PixelState(newC, motionDepth,
                        current.prevNdcX(), current.prevNdcY(), current.prevNdcZ(), current.prevNdcW(),
                        current.covClipDepth(), current.covFragDepth());
            }
            return new TranslucentMotionReplayLog.PixelState(newC, fragDepth,
                    prevNdcX, prevNdcY, prevNdcZ, prevNdcW, currentClipDepth, fragDepth);
        }
        if (!writesColorDepth) {
            return current;
        }
        if (newC > oldC) {
            if (newC >= motionDepth && newC != motionDepth) {
                return new TranslucentMotionReplayLog.PixelState(newC, newC,
                        0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -1.0f);
            }
        } else if (newC < oldC) {
            if (motionDepth <= oldC && newC != motionDepth) {
                return new TranslucentMotionReplayLog.PixelState(newC, newC,
                        0.0f, 0.0f, 0.0f, 0.0f, 0.0f, -1.0f);
            }
        }
        return new TranslucentMotionReplayLog.PixelState(newC, motionDepth,
                current.prevNdcX(), current.prevNdcY(), current.prevNdcZ(), current.prevNdcW(),
                current.covClipDepth(), current.covFragDepth());
    }
}
