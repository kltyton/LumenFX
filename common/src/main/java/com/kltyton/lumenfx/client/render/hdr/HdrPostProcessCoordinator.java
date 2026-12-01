package com.kltyton.lumenfx.client.render.hdr;

import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantVisualsCompat;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Coordinates LumenFX HDR bloom, tonemapping, and volumetric exposure with Minecraft vanilla
 * post-processing, Iris/Shaderpacks, and Vibrant Visuals linear pipelines (L46/L47).
 *
 * <p>Guarantees that HDR bloom and tonemapping are never applied twice when an external shaderpack
 * or native linear/Vibrant pipeline owns final scene tone reproduction.</p>
 */
public final class HdrPostProcessCoordinator {
    public record State(
            boolean externalPostOwner,
            boolean linearHdrTarget,
            boolean shouldRunLumenBloom,
            boolean shouldRunLumenTonemap,
            float effectiveBloomIntensity,
            float effectiveExposureScale,
            ColourEncoding colourEncoding
    ) { }

    public record Metrics(
            long bloomPasses,
            long tonemapPasses,
            long externalPostYields,
            long gpuEncodePasses,
            int lastNativeEncodeMode,
            int lastExternalTransferMode
    ) { }

    private static volatile float userBloomScale = 1.0f;
    private static volatile float userExposureScale = 1.0f;
    private static final AtomicLong BLOOM_PASSES = new AtomicLong();
    private static final AtomicLong TONEMAP_PASSES = new AtomicLong();
    private static final AtomicLong EXTERNAL_POST_YIELDS = new AtomicLong();
    private static final AtomicLong GPU_ENCODE_PASSES = new AtomicLong();
    private static volatile int lastNativeEncodeMode = -1;
    private static volatile int lastExternalTransferMode = -1;

    private HdrPostProcessCoordinator() { }

    public static void setUserBloomScale(float scale) {
        userBloomScale = Float.isFinite(scale) ? Math.max(0.0f, Math.min(4.0f, scale)) : 1.0f;
    }

    public static void setUserExposureScale(float scale) {
        userExposureScale = Float.isFinite(scale) ? Math.max(0.1f, Math.min(8.0f, scale)) : 1.0f;
    }

    /** Resolves the active HDR/post-processing coordination state for the current frame. */
    public static State resolve(boolean lumenHdrComposing, boolean externalSceneOwner) {
        boolean shaderpack = ShaderpackCompat.isShaderPackInUse();
        var vibrantEnv = VibrantVisualsCompat.queryEnvironment();
        boolean externalPost = externalSceneOwner || shaderpack || vibrantEnv.deferredLighting();
        boolean linearTarget = lumenHdrComposing || vibrantEnv.encoding() == ColourEncoding.LINEAR || shaderpack;
        boolean runBloom = lumenHdrComposing && !externalPost && userBloomScale > 0.001f;
        boolean runTonemap = lumenHdrComposing && !externalPost;
        float bloom = runBloom ? userBloomScale : 0.0f;
        float exposure = externalPost ? 1.0f : userExposureScale * vibrantEnv.emissiveScale();
        ColourEncoding encoding = linearTarget ? ColourEncoding.LINEAR : ColourEncoding.SRGB;
        return new State(externalPost, linearTarget, runBloom, runTonemap, bloom, exposure, encoding);
    }

    /**
     * Resolves the shader transfer encoding code for {@link WorldHdrCapture} native composition
     * ({@code 1} = linear-to-sRGB display encode when LumenFX owns tonemapping; {@code 0} = linear
     * pass-through when an external post-processor such as Vibrant/deferred owns final tone mapping).
     */
    public static int nativeEncodeShaderCode(State state) {
        return state != null && state.shouldRunLumenTonemap() ? 1 : 0;
    }

    /**
     * Resolves the shader transfer encoding code at the external shaderpack handoff boundary (L46/L47).
     * When an external shaderpack/pipeline owns final Bloom and Tonemapping ({@code externalPostOwner == true}),
     * LumenFX skips Bloom and Tonemap and uses linear pass-through ({@code 0}) whenever the handoff buffer
     * is linear (or floating-point unknown), performing an explicit boundary color-space conversion
     * ({@code 1} for sRGB, {@code 2} for Gamma 2.2) only when the external target texture explicitly requires it.
     */
    public static int externalTransferEncodeCode(State state, ColourEncoding targetEncoding, boolean floatingPointTarget) {
        if (state == null || state.externalPostOwner()) {
            ColourEncoding resolved = targetEncoding != null
                    ? targetEncoding.orDefaultForFormat(floatingPointTarget)
                    : (floatingPointTarget ? ColourEncoding.LINEAR : ColourEncoding.SRGB);
            return resolved == ColourEncoding.LINEAR ? 0 : resolved.shaderCode();
        }
        return nativeEncodeShaderCode(state);
    }

    public static void recordBloomPass() { BLOOM_PASSES.incrementAndGet(); }
    public static void recordTonemapPass() { TONEMAP_PASSES.incrementAndGet(); }
    public static void recordExternalPostYield() { EXTERNAL_POST_YIELDS.incrementAndGet(); }

    public static void recordGpuEncodePass(boolean externalHandoff, int encodeMode) {
        GPU_ENCODE_PASSES.incrementAndGet();
        if (externalHandoff) {
            lastExternalTransferMode = encodeMode;
        } else {
            lastNativeEncodeMode = encodeMode;
        }
    }

    public static Metrics metrics() {
        return new Metrics(
                BLOOM_PASSES.get(),
                TONEMAP_PASSES.get(),
                EXTERNAL_POST_YIELDS.get(),
                GPU_ENCODE_PASSES.get(),
                lastNativeEncodeMode,
                lastExternalTransferMode);
    }

    public static void resetMetrics() {
        BLOOM_PASSES.set(0L);
        TONEMAP_PASSES.set(0L);
        EXTERNAL_POST_YIELDS.set(0L);
        GPU_ENCODE_PASSES.set(0L);
        lastNativeEncodeMode = -1;
        lastExternalTransferMode = -1;
    }

    public static State current() {
        var hdr = WorldHdrCapture.INSTANCE;
        return resolve(hdr.composing(), hdr.externalSceneOwner());
    }
}
