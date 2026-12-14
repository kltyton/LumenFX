package com.kltyton.lumenfx.client.render.scene.surface;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.pipeline.LumenBlendFunction;
import com.kltyton.lumenfx.gpu.pipeline.LumenColorTargetState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenTextureTarget;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalDouble;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.UnaryOperator;
import net.minecraft.client.Minecraft;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;
import com.kltyton.lumenfx.compat.LumenCollections;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.mojang.logging.LogUtils;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import org.joml.Vector4fc;
import org.slf4j.Logger;

/** Material attachments share the host draw's actual depth, clipping and callbacks. */
public final class SceneSurfaceCapture implements AutoCloseable {
    /** Normal RGB carries transmission and W native AO; geometry stores view XY, reception bits and device depth. */
    public record Surfaces(LumenGpuTextureView albedo, LumenGpuTextureView normalAmbient, LumenGpuTextureView positionDepth, int width, int height,
                           @Nullable NativeMaterialResponse materialResponse) {
        public Surfaces(LumenGpuTextureView albedo, LumenGpuTextureView normalAmbient, LumenGpuTextureView positionDepth, int width, int height) {
            this(albedo, normalAmbient, positionDepth, width, height, null);
        }
    }
    public record Expansion(LumenRenderPassDescriptor descriptor, UnaryOperator<LumenRenderPipeline> pipeline) { }
    private static final Logger LOGGER = LogUtils.getLogger();
    private static final AtomicLong NEXT = new AtomicLong();
    private static @Nullable SceneSurfaceCapture active;
    private record Variant(LumenRenderPipeline pipeline, boolean materialResponse) { }
    private final Map<Variant, LumenRenderPipeline> variants = new HashMap<>();
    private @Nullable SceneSurfaceShaderAdapter shaders;
    private LumenTextureTarget albedo, normals, positions;
    private @Nullable LumenTextureTarget responseBase, responseZero, responseUnit;
    private LumenRenderTarget source;
    private boolean frame;
    private boolean materialResponse;
    private boolean attachmentsClean;
    private boolean prewarming;

    /**
     * Prewarms scene surface capture MRT targets at {@code (width, height)} and precompiles standard
     * world pipeline variants (including 7-attachment material response variants and OpenGL MRT FBOs
     * when {@code includeMaterialResponse} is true).
     */
    public int prewarm(int width, int height, boolean includeMaterialResponse) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.tryGetDevice();
        if (device == null) return 0;
        var mainTarget = LumenGpu.mainRenderTarget();
        LumenRenderTarget probeTarget = mainTarget != null && width > 0 && height > 0
                && mainTarget.width == width && mainTarget.height == height ? mainTarget : null;
        var hostPipelines = device.standardWorldPipelines();
        if (!hostPipelines.isEmpty()) {
            return prewarm(hostPipelines, includeMaterialResponse, width, height, probeTarget);
        }
        if (width > 0 && height > 0) {
            int maxAttachments = device.getDeviceInfo().limits().maxColorAttachments();
            if (maxAttachments >= 4) {
                resize(width, height);
                if (includeMaterialResponse && maxAttachments >= 7) {
                    resizeResponse(width, height);
                }
            }
        }
        return 0;
    }

    /**
     * Precompiles world surface capture variants for standard host pipelines on the render thread
     * before live capture begins, avoiding synchronous shader compilation stalls on first combat frame.
     */
    public int prewarm(List<LumenRenderPipeline> hostPipelines, boolean includeMaterialResponse) {
        return prewarm(hostPipelines, includeMaterialResponse, 0, 0, null);
    }

    public int prewarm(List<LumenRenderPipeline> hostPipelines, boolean includeMaterialResponse,
                       int viewportWidth, int viewportHeight, @Nullable LumenRenderTarget linearScene) {
        LumenGpu.assertOnRenderThread();
        if (hostPipelines.isEmpty()) return 0;
        var device = LumenGpu.getDevice();
        int maxAttachments = device.getDeviceInfo().limits().maxColorAttachments();
        if (maxAttachments < 4) return 0;
        boolean warmResponse = includeMaterialResponse && maxAttachments >= 7;
        long startNs = System.nanoTime();
        int compiled = 0;
        int skipped = 0;
        prewarming = true;
        try {
            for (var host : hostPipelines) {
                if (host == null) continue;
                try {
                    if (!variants.containsKey(new Variant(host, false))) {
                        variant(host, false);
                        compiled++;
                    }
                    if (warmResponse && !variants.containsKey(new Variant(host, true))) {
                        variant(host, true);
                        compiled++;
                    }
                } catch (RuntimeException ignored) {
                    skipped++;
                }
            }
            if (viewportWidth > 0 && viewportHeight > 0) {
                resize(viewportWidth, viewportHeight);
                if (warmResponse) resizeResponse(viewportWidth, viewportHeight);
                if (device.isOpenGl() && linearScene != null
                        && linearScene.width == viewportWidth && linearScene.height == viewportHeight
                        && linearScene.getColorTextureView() != null && linearScene.getDepthTextureView() != null) {
                    var encoder = device.createCommandEncoder();
                    var desc = LumenRenderPassDescriptor.create(() -> "LumenFX.Prewarm.SceneSurfaceMrt")
                            .withColorAttachment(linearScene.getColorTextureView(), Optional.empty())
                            .withColorAttachment(albedo.getColorTextureView(), Optional.empty())
                            .withColorAttachment(normals.getColorTextureView(), Optional.empty())
                            .withColorAttachment(positions.getColorTextureView(), Optional.empty())
                            .withDepthAttachment(linearScene.getDepthTextureView(), OptionalDouble.empty())
                            .withRenderArea(new LumenRenderPass.RenderArea(0, 0, viewportWidth, viewportHeight));
                    try (var pass = encoder.createRenderPass(desc)) { }
                    if (warmResponse && responseBase != null && responseZero != null && responseUnit != null) {
                        var desc7 = LumenRenderPassDescriptor.create(() -> "LumenFX.Prewarm.SceneSurfaceMrt7")
                                .withColorAttachment(linearScene.getColorTextureView(), Optional.empty())
                                .withColorAttachment(albedo.getColorTextureView(), Optional.empty())
                                .withColorAttachment(normals.getColorTextureView(), Optional.empty())
                                .withColorAttachment(positions.getColorTextureView(), Optional.empty())
                                .withColorAttachment(responseBase.getColorTextureView(), Optional.empty())
                                .withColorAttachment(responseZero.getColorTextureView(), Optional.empty())
                                .withColorAttachment(responseUnit.getColorTextureView(), Optional.empty())
                                .withDepthAttachment(linearScene.getDepthTextureView(), OptionalDouble.empty())
                                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, viewportWidth, viewportHeight));
                        try (var pass = encoder.createRenderPass(desc7)) { }
                    }
                }
            }
        } finally {
            prewarming = false;
        }
        double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
        LOGGER.info("LumenFX pipeline prewarm [scene_surface]: precompiled {} variants (skipped={}, cached={}, materialResponse={}, backend={}) in {} ms",
                compiled, skipped, variants.size(), warmResponse, device.getDeviceInfo().backendName(),
                String.format(Locale.ROOT, "%.2f", elapsedMs));
        return compiled;
    }

    public void begin(LumenRenderTarget scene) {
        begin(scene, false);
    }

    public void begin(LumenRenderTarget scene, boolean materialResponse) {
        LumenGpu.assertOnRenderThread();
        if (active != null) throw new IllegalStateException("World surface capture is already active");
        resize(scene.width, scene.height);
        if (materialResponse) resizeResponse(scene.width, scene.height);
        this.materialResponse = materialResponse;
        source = scene; frame = true; active = this;
        var encoder = LumenGpu.getDevice().createCommandEncoder();
        var clear = new Vector4f();
        encoder.clearColorTexture(albedo.getColorTexture(), clear);
        encoder.clearColorTexture(normals.getColorTexture(), clear);
        encoder.clearColorTexture(positions.getColorTexture(), clear);
        if (materialResponse) {
            encoder.clearColorTexture(responseBase.getColorTexture(), clear);
            encoder.clearColorTexture(responseZero.getColorTexture(), clear);
            encoder.clearColorTexture(responseUnit.getColorTexture(), clear);
        }
        attachmentsClean = true;
    }

    public void end() { if (active == this) active = null; attachmentsClean = false; }
    public void discardFrame() { end(); frame = false; }
    public @Nullable Surfaces surfaces() {
        return !frame ? null : new Surfaces(albedo.getColorTextureView(), normals.getColorTextureView(), positions.getColorTextureView(), source.width, source.height,
                !materialResponse ? null : new NativeMaterialResponse(responseBase.getColorTextureView(), responseZero.getColorTextureView(), responseUnit.getColorTextureView()));
    }

    static boolean matchesSourceTargets(
            @Nullable LumenGpuTexture passColor,
            @Nullable LumenGpuTexture passDepth,
            @Nullable LumenGpuTexture sourceColor,
            @Nullable LumenGpuTexture sourceDepth
    ) {
        return passColor != null && passDepth != null
                && sourceColor != null && sourceDepth != null
                && Objects.equals(passColor, sourceColor)
                && Objects.equals(passDepth, sourceDepth);
    }

    public static @Nullable Expansion expand(LumenRenderPassDescriptor descriptor) {
        SceneSurfaceCapture capture = active;
        if (capture == null || capture.source == null || descriptor.depthAttachment == null
                || descriptor.colorAttachments.size() != 1) return null;
        var color = LumenCollections.first(descriptor.colorAttachments);
        if (color == null || color.textureView() == null || descriptor.depthAttachment.textureView() == null) return null;
        if (!matchesSourceTargets(
                color.textureView().texture(),
                descriptor.depthAttachment.textureView().texture(),
                capture.source.getColorTexture(),
                capture.source.getDepthTexture())) return null;
        int attachments = capture.materialResponse ? 7 : 4;
        if (LumenGpu.getDevice().getDeviceInfo().limits().maxColorAttachments() < attachments)
            throw new IllegalStateException("World material capture requires " + attachments + " color attachments");
        var expanded = LumenRenderPassDescriptor.create(descriptor.label()).withColorAttachment(color.textureView(), color.clearValue())
                .withDepthAttachment(descriptor.depthAttachment.textureView(), descriptor.depthAttachment.clearValue())
                .withRenderArea(Objects.requireNonNull(descriptor.renderArea));
        boolean hostClears = color.clearValue().isPresent() || descriptor.depthAttachment.clearValue().isPresent();
        boolean alreadyClean = capture.attachmentsClean;
        capture.attachmentsClean = false;
        Optional<Vector4fc> clear = hostClears && !alreadyClean
                ? Optional.of(new Vector4f()) : Optional.empty();
        expanded.withColorAttachment(capture.albedo.getColorTextureView(), clear)
                .withColorAttachment(capture.normals.getColorTextureView(), clear)
                .withColorAttachment(capture.positions.getColorTextureView(), clear);
        if (capture.materialResponse) {
            Optional<Vector4fc> responseColorClear = color.clearValue();
            if (alreadyClean && responseColorClear.isPresent() && isZeroClear(responseColorClear.get())) {
                responseColorClear = Optional.empty();
            }
            expanded.withColorAttachment(capture.responseBase.getColorTextureView(), clear)
                    .withColorAttachment(capture.responseZero.getColorTextureView(), responseColorClear)
                    .withColorAttachment(capture.responseUnit.getColorTextureView(), responseColorClear);
        }
        return new Expansion(expanded, capture::variant);
    }

    private static boolean isZeroClear(Vector4fc value) {
        return value.x() == 0.0f && value.y() == 0.0f && value.z() == 0.0f && value.w() == 0.0f;
    }

    private LumenRenderPipeline variant(LumenRenderPipeline host) {
        return variant(host, materialResponse);
    }

    private LumenRenderPipeline variant(LumenRenderPipeline host, boolean response) {
        var key = new Variant(host, response);
        LumenRenderPipeline cached = variants.get(key);
        if (cached != null) return cached;
        long startNs = prewarming ? 0L : System.nanoTime();
        var color = host.getColorTargetState();
        var blend = color.blendFunction();
        boolean colorWrites = (color.writeMask() & 7) != 0;
        boolean affineBlend = !response || !colorWrites || NativeSurfaceResponseContract.isAffineBlend(blend);
        boolean opaque = blend.isEmpty() && host.getDepthStencilState() != null && colorWrites;
        boolean transmission = affineBlend && colorWrites && (blend.equals(Optional.of(LumenBlendFunction.TRANSLUCENT))
                || blend.equals(Optional.of(LumenBlendFunction.TRANSLUCENT_PREMULTIPLIED_ALPHA)));
        var mode = !affineBlend ? SceneSurfaceShaderAdapter.Mode.IGNORE
                : opaque ? SceneSurfaceShaderAdapter.Mode.OPAQUE
                : transmission ? SceneSurfaceShaderAdapter.Mode.TRANSMISSION : SceneSurfaceShaderAdapter.Mode.IGNORE;
        if (shaders == null) shaders = new SceneSurfaceShaderAdapter(LumenGpu.defaultShaderSource());
        var set = shaders.create(host, mode, response);
        var builder = host.toBuilder()
                .withLocation(LumenRenderPipeline.derivedLocation(host, "pipeline/scene_surface/" + NEXT.getAndIncrement()))
                .withVertexShader(set.vertex()).withFragmentShader(set.fragment())
                .withColorTargetState(0, color)
                .withColorTargetState(1, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA16_FLOAT, opaque ? LumenColorTargetState.WRITE_ALL : 0))
                .withColorTargetState(2, new LumenColorTargetState(transmission ? blend : Optional.empty(),
                        LumenGpuFormat.RGBA16_FLOAT, opaque ? LumenColorTargetState.WRITE_ALL : transmission ? 7 : 0))
                .withColorTargetState(3, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA32_FLOAT, opaque ? LumenColorTargetState.WRITE_ALL : 0));
        if (response) {
            builder.withColorTargetState(4, new LumenColorTargetState(Optional.empty(), LumenGpuFormat.RGBA16_FLOAT, opaque ? 15 : 0));
            for (int i = 5; i < 7; i++) builder.withColorTargetState(i,
                    new LumenColorTargetState(affineBlend ? blend : Optional.empty(), LumenGpuFormat.RGBA16_FLOAT, affineBlend ? color.writeMask() : 0));
        }
        LumenRenderPipeline pipeline = builder.build();
        if (!LumenGpu.getDevice().precompilePipeline(pipeline, set.source()).isValid())
            throw new IllegalArgumentException("World surface pipeline failed to compile: " + host.getLocation());
        variants.put(key, pipeline);
        if (!prewarming) {
            double elapsedMs = (System.nanoTime() - startNs) / 1_000_000.0;
            LOGGER.info("LumenFX pipeline bind [scene_surface]: compiled variant {} (host={}, mode={}, response={}) in {} ms",
                    pipeline.getLocation(), host.getLocation(), mode, response,
                    String.format(Locale.ROOT, "%.2f", elapsedMs));
        }
        return pipeline;
    }

    private void resize(int width, int height) {
        if (albedo == null) {
            albedo = new LumenTextureTarget("LumenFX surface base", width, height, false, LumenGpuFormat.RGBA16_FLOAT);
            try {
                normals = new LumenTextureTarget("LumenFX surface normal and AO", width, height, false, LumenGpuFormat.RGBA16_FLOAT);
                positions = new LumenTextureTarget("LumenFX surface position", width, height, false, LumenGpuFormat.RGBA32_FLOAT);
            } catch (RuntimeException | Error error) { close(); throw error; }
        } else if (albedo.width != width || albedo.height != height) {
            albedo.resize(width, height); normals.resize(width, height); positions.resize(width, height);
        }
    }

    private void resizeResponse(int width, int height) {
        if (responseBase == null) {
            try {
                responseBase = new LumenTextureTarget("LumenFX material texture base", width, height, false, LumenGpuFormat.RGBA16_FLOAT);
                responseZero = new LumenTextureTarget("LumenFX material zero response", width, height, false, LumenGpuFormat.RGBA16_FLOAT);
                responseUnit = new LumenTextureTarget("LumenFX material unit response", width, height, false, LumenGpuFormat.RGBA16_FLOAT);
            } catch (RuntimeException | Error error) { close(); throw error; }
        } else if (responseBase.width != width || responseBase.height != height) {
            responseBase.resize(width, height); responseZero.resize(width, height); responseUnit.resize(width, height);
        }
    }

    @Override public void close() {
        end(); frame = false; source = null;
        if (albedo != null) albedo.destroyBuffers();
        if (normals != null) normals.destroyBuffers();
        if (positions != null) positions.destroyBuffers();
        if (responseBase != null) responseBase.destroyBuffers();
        if (responseZero != null) responseZero.destroyBuffers();
        if (responseUnit != null) responseUnit.destroyBuffers();
        responseBase = responseZero = responseUnit = null; materialResponse = false;
        albedo = normals = positions = null; shaders = null; variants.clear();
    }
}
