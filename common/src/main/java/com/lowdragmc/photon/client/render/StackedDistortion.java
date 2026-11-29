/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.render;

import com.lowdragmc.photon.Photon;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.pipeline.LumenBindGroupLayout;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendEquation;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFactor;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenUniformType;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import net.minecraft.client.Minecraft;
import org.joml.Vector4f;

import javax.annotation.Nullable;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Distortions that add up: each adds its push into a frame-sized RGBA16F sum, and the frame is bent once by the total,
 * so hazes in front of each other bend together. rg is the push in screen uv, b how far the tints darken, a the nearest
 * one's {@code 1 / (1 + eye)}, kept by a MAX on alpha ({@link #STACK_BLEND}). {@link #INLINE} is bent at the end of
 * each in-place drain. The deferred layer bends the frame after it is composited.
 */
public final class StackedDistortion {
    /** Colour adds up; alpha keeps the nearest, the larger {@code 1 / (1 + eye)}. */
    public static final LumenBlendFunction STACK_BLEND = new LumenBlendFunction(
            new LumenBlendEquation(LumenBlendFactor.ONE, LumenBlendFactor.ONE, LumenBlendOp.ADD),
            new LumenBlendEquation(LumenBlendFactor.ONE, LumenBlendFactor.ONE, LumenBlendOp.MAX));
    private static final int USAGE = LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_RENDER_ATTACHMENT
            | LumenGpuTexture.USAGE_COPY_DST;
    /** Frames a size's buffers may go unused before they are freed. */
    private static final int IDLE_FRAMES = 120;
    /** The stacked variants of the materials' pipelines — the drain draws exactly these into the offsets. */
    private static final Set<LumenRenderPipeline> STACKED = ConcurrentHashMap.newKeySet();
    /** The bend, per format of the frame it bends: the in-place draw target, or the output a layer merged onto. */
    private static final Map<LumenGpuFormat, LumenRenderPipeline> BENDS = new ConcurrentHashMap<>();

    public static final Accumulator INLINE = new Accumulator("Photon stacked distortion");
    public static final Accumulator LAYER = new Accumulator("Photon stacked distortion (layer)");

    private static int frame;

    private StackedDistortion() {
    }

    public static boolean available() {
        return LumenGpu.tryGetDevice() != null;
    }

    /** Compile the bends of the formats a frame comes in ahead of the first stacked draw. */
    public static void preload() {
        var device = LumenGpu.getDevice();
        device.precompilePipeline(bendPipeline(PhotonPipelines.HDR_FORMAT));
        device.precompilePipeline(bendPipeline(
                LumenGpu.mainRenderTarget().getColorTexture().getFormat()));
    }

    public static LumenRenderPipeline mark(LumenRenderPipeline pipeline) {
        STACKED.add(pipeline);
        return pipeline;
    }

    /** See {@link PhotonPipelines#release}. */
    static void unmark(LumenRenderPipeline pipeline) {
        STACKED.remove(pipeline);
    }

    public static boolean isStacked(LumenRenderPipeline pipeline) {
        return STACKED.contains(pipeline);
    }

    /** Frame boundary: offsets a frame never bent must not land on the next one; long-unused buffers are freed. */
    public static void endFrame() {
        frame++;
        INLINE.endFrame();
        LAYER.endFrame();
    }

    private static LumenRenderPipeline bendPipeline(LumenGpuFormat format) {
        return BENDS.computeIfAbsent(format, f -> PhotonFullscreenPass.builder(Photon.id("core/kila_stack"))
                .withLocation(Photon.id("pipeline/kila_stack_" + f.name().toLowerCase(Locale.ROOT)))
                .withBindGroupLayout(LumenBindGroupLayout.builder()
                        .withSampler("DiffuseSampler")
                        .withSampler("OffsetSampler")
                        .withSampler("DepthSampler")
                        .withUniform(PhotonEngineUniforms.UBO_NAME, LumenUniformType.UNIFORM_BUFFER)
                        .build())
                // the frame's alpha is not ours: in the editor it is the coverage the PIP composite reads
                .withColorTargetState(new LumenColorTargetState(Optional.empty(), f, LumenColorTargetState.WRITE_COLOR))
                .build());
    }

    /**
     * One sum of offsets and the copies its bend reads, kept per frame size: the world and an editor scene draw into
     * targets of different sizes in the same frame. Render thread only.
     */
    public static final class Accumulator {
        private final String label;
        private final Map<Long, Buffers> bySize = new HashMap<>();

        private Accumulator(String label) {
            this.label = label;
        }

        private static long size(int width, int height) {
            return ((long) width << 32) | (height & 0xFFFFFFFFL);
        }

        /**
         * What a stacked draw into a {@code width x height} frame adds into — cleared before the first one since the
         * last bend. Before the pass opens.
         */
        public LumenGpuTextureView target(int width, int height) {
            var buffers = bySize.get(size(width, height));
            if (buffers == null) {
                // a new size is most often a resize: what neither this frame nor the last used would pile up
                bySize.values().removeIf(stale -> {
                    if (frame - stale.lastUsed <= 1) return false;
                    stale.close();
                    return true;
                });
                buffers = new Buffers(label, width, height);
                bySize.put(size(width, height), buffers);
            }
            buffers.lastUsed = frame;
            if (!buffers.pending) {
                LumenGpu.getDevice().createCommandEncoder().clearColorTexture(buffers.offsets,
                        new Vector4f(0, 0, 0, 0));
                buffers.pending = true;
            }
            return buffers.offsetsView;
        }

        /**
         * Bend {@code frame} by what was summed for its size and start over; {@code depth} the frame's own, sampled
         * through a copy. Inside {@code scissor} when one is given.
         */
        public void bend(@Nullable LumenGpuTextureView frame, @Nullable LumenGpuTextureView depth,
                         @Nullable LumenScissorState scissor) {
            if (frame == null || depth == null) return;
            var buffers = bySize.get(size(frame.getWidth(0), frame.getHeight(0)));
            if (buffers == null || !buffers.pending) return;
            buffers.pending = false;
            var engine = PhotonEngineUniforms.currentSlice();
            var frameCopy = buffers.frameCopy.copyOf(frame);
            var depthCopy = buffers.depthCopy.copyOf(depth);
            if (engine == null || frameCopy == null || depthCopy == null) return;
            var linear = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR);
            var nearest = LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.NEAREST);
            PhotonFullscreenPass.draw("Photon stacked distortion bend", bendPipeline(frame.texture().getFormat()),
                    frame, scissor, pass -> {
                        pass.bindTexture("DiffuseSampler", frameCopy, linear);
                        pass.bindTexture("OffsetSampler", buffers.offsetsView, nearest);
                        pass.bindTexture("DepthSampler", depthCopy, nearest);
                        pass.setUniform(PhotonEngineUniforms.UBO_NAME, engine);
                    });
        }

        private void endFrame() {
            bySize.values().removeIf(buffers -> {
                buffers.pending = false;
                if (frame - buffers.lastUsed < IDLE_FRAMES) return false;
                buffers.close();
                return true;
            });
        }
    }

    /** One size's offsets, and the frame and depth copies a bend samples. */
    private static final class Buffers {
        final LumenGpuTexture offsets;
        final LumenGpuTextureView offsetsView;
        final PhotonTextureCopy frameCopy;
        final PhotonTextureCopy depthCopy;
        /** offsets were added since the last bend */
        boolean pending;
        int lastUsed;

        Buffers(String label, int width, int height) {
            var device = LumenGpu.getDevice();
            offsets = device.createTexture(() -> label, USAGE, PhotonPipelines.HDR_FORMAT, width, height, 1, 1);
            offsetsView = device.createTextureView(offsets);
            frameCopy = new PhotonTextureCopy(label + " frame");
            depthCopy = new PhotonTextureCopy(label + " depth");
        }

        void close() {
            offsetsView.close();
            offsets.close();
            frameCopy.close();
            depthCopy.close();
        }
    }
}
