package com.kltyton.lumenfx.client.compat.shaderpack;

import java.util.Objects;

/**
 * Snapshot of active shaderpack (Iris / Oculus) conditional interop capabilities for the current runtime.
 * Features that depend on an external shaderpack (G-buffer material capture, motion vectors, shaderpack
 * depth buffers) activate automatically when the host mod is installed and a pack is enabled, and degrade
 * cleanly with zero cost otherwise.
 */
public record ShaderpackInteropCapabilities(
        boolean modDetected,
        String providerName,
        boolean shaderPackInUse,
        boolean sceneDepthAvailable,
        boolean gbufferMaterialCaptureAvailable,
        boolean motionVectorInteropAvailable,
        boolean renderingShadowPass
) {
    public static final ShaderpackInteropCapabilities NONE = new ShaderpackInteropCapabilities(
            false, "None", false, false, false, false, false);

    public ShaderpackInteropCapabilities {
        Objects.requireNonNull(providerName, "providerName");
    }
}
