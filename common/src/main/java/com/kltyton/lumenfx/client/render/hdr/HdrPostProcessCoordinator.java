package com.kltyton.lumenfx.client.render.hdr;

import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantVisualsCompat;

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

    private static volatile float userBloomScale = 1.0f;
    private static volatile float userExposureScale = 1.0f;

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

    public static State current() {
        var hdr = WorldHdrCapture.INSTANCE;
        return resolve(hdr.composing(), hdr.externalSceneOwner());
    }
}
