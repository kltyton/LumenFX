/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.kltyton.lumenfx.LumenFx;
import com.lowdragmc.photon.Photon;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import net.minecraft.resources.Identifier;

import javax.annotation.Nullable;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * One NDC-covering triangle for particle-layer composition and attachment copies.
 */
public final class PhotonFullscreenPass {

    private PhotonFullscreenPass() {
    }

    /** A pipeline builder over the fullscreen triangle — samplers and state are the caller's. */
    public static LumenRenderPipeline.Builder builder(Identifier fragmentShader) {
        return LumenRenderPipeline.builder()
                .withVertexShader(LumenFx.id("post/fullscreen"))
                .withPrimitiveTopology(LumenPrimitiveTopology.TRIANGLES)
                .withCull(false)
                .withFragmentShader(fragmentShader);
    }

    public static LumenColorTargetState opaqueTarget(LumenGpuFormat format) {
        return new LumenColorTargetState(Optional.empty(), format, LumenColorTargetState.WRITE_ALL);
    }

    /** {@code bind} must bind everything the pipeline declares; no default uniforms are bound. */
    public static void draw(String label, LumenRenderPipeline pipeline, LumenGpuTextureView target,
                            Consumer<LumenRenderPass> bind) {
        draw(label, pipeline, target, null, bind);
    }

    public static void draw(String label, LumenRenderPipeline pipeline, LumenGpuTextureView target,
                            @Nullable LumenScissorState scissor, Consumer<LumenRenderPass> bind) {
        draw(label, pipeline, target, null, scissor, bind);
    }

    /** With a depth attachment, for a pipeline whose state tests or writes depth (Vulkan requires the pair). */
    public static void draw(String label, LumenRenderPipeline pipeline, LumenGpuTextureView target,
                            @Nullable LumenGpuTextureView depth, @Nullable LumenScissorState scissor,
                            Consumer<LumenRenderPass> bind) {
        try (var pass = LumenGpu.getDevice().createCommandEncoder().createRenderPass(
                () -> label, target, Optional.empty(), depth, OptionalDouble.empty())) {
            pass.setPipeline(pipeline);
            if (scissor != null && scissor.enabled()) {
                pass.enableScissor(scissor.x(), scissor.y(), scissor.width(), scissor.height());
            }
            bind.accept(pass);
            pass.draw(3, 1, 0, 0);
        }
    }

    // ---- format-converting copies ---------------------------------------------------------------

    private static final Map<LumenGpuFormat, LumenRenderPipeline> COPY_PIPELINES = new ConcurrentHashMap<>();

    private static LumenRenderPipeline copyPipeline(LumenGpuFormat format) {
        return COPY_PIPELINES.computeIfAbsent(format, f -> builder(Photon.id("core/photon_copy"))
                .withLocation(Photon.id("pipeline/copy_" + f.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(LumenBindGroupLayout.builder().withSampler("InSampler").build())
                .withColorTargetState(opaqueTarget(f))
                .build());
    }

    public static void precompileCopy(LumenGpuFormat format) {
        LumenGpu.getDevice().precompilePipeline(copyPipeline(format));
    }

    /** A same-size copy across formats (e.g. RGBA8 ↔ RGBA16F), which {@code copyTextureToTexture} cannot do. */
    public static void copy(String label, LumenGpuTextureView source, LumenGpuTextureView destination,
                            @Nullable LumenScissorState scissor) {
        var sampler = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
        draw(label, copyPipeline(destination.texture().getFormat()), destination, scissor,
                pass -> pass.bindTexture("InSampler", source, sampler));
    }
}
