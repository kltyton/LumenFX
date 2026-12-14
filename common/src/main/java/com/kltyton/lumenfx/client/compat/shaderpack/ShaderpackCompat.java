package com.kltyton.lumenfx.client.compat.shaderpack;

import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.client.compat.vibrant.VibrantVisualsCompat;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.platform.LumenPlatform;

public final class ShaderpackCompat {
    public static final String IRIS_MOD_ID = "iris";
    public static final String SODIUM_MOD_ID = "sodium";
    public static final String MINIMUM_IRIS_VERSION = "1.11.4";

    private static final InstalledIris NO_IRIS = new InstalledIris(null, false, false);
    private static volatile InstalledIris installedIris;

    private record InstalledIris(String version, boolean supported, boolean openGlOnly) { }

    private static InstalledIris installedIris() {
        InstalledIris cached = installedIris;
        if (cached != null) return cached;
        // Loader metadata can be unavailable during bootstrap. A discovered mod is fixed for this process.
        String version = LumenPlatform.modVersion(IRIS_MOD_ID);
        if (version == null) return NO_IRIS;
        String base = baseVersion(version);
        cached = new InstalledIris(version, isVersionAtLeast(base, 1, 11, 4), !isVersionAtLeast(base, 1, 12, 0));
        installedIris = cached;
        return cached;
    }

    public static boolean isIrisPresent() {
        return LumenPlatform.isModLoaded(IRIS_MOD_ID);
    }

    public static boolean isSodiumPresent() {
        return LumenPlatform.isModLoaded(SODIUM_MOD_ID);
    }

    public static boolean isShaderpackActive() {
        return isShaderPackInUse();
    }

    /**
     * When an Iris shaderpack or deferred Vibrant Visuals host pipeline owns translucent composition,
     * LumenFX routes particles through the shaderpack composite stage rather than vanilla OIT buckets.
     */
    public static boolean shouldBypassVanillaOit() {
        return isShaderPackInUse()
                || VibrantVisualsCompat.isHostVibrantModeDetected();
    }

    public static boolean isSupportedIrisPresent() {
        return installedIris().supported();
    }

    public static boolean isIrisVersionAtLeast(final int major, final int minor, final int patch) {
        String version = installedIris().version();
        return version != null && isVersionAtLeast(baseVersion(version), major, minor, patch);
    }

    public static boolean isSupportedIrisVersion(final String version) {
        return isVersionAtLeast(baseVersion(version), 1, 11, 4);
    }

    /**
     * Iris 1.11.x requires OpenGL; Iris 1.12+ supports both OpenGL and Vulkan via RenderBackend.
     */
    public static boolean isIrisOpenGlOnly() {
        return installedIris().openGlOnly();
    }

    public static String irisVersion() {
        return installedIris().version();
    }

    public static boolean initializeIrisBridge() {
        if (!isSupportedIrisPresent() || !isIrisBackendCompatible()) {
            return false;
        }
        return IrisBridge.initialize();
    }

    public static boolean isIrisBridgeActive() {
        return isSupportedIrisPresent() && isIrisBackendCompatible() && IrisBridge.isActive();
    }

    public static boolean isShaderPackInUse() {
        return isSupportedIrisPresent() && isIrisBackendCompatible() && IrisBridge.isShaderPackInUse();
    }

    public static LumenGpuTexture activeSceneDepth() {
        return isIrisBridgeActive() ? IrisBridge.activeSceneDepth() : null;
    }

    public static String unavailableReason() {
        if (!isSupportedIrisPresent()) {
            return isIrisPresent()
                    ? "Unsupported Iris version: " + irisVersion()
                    : "Iris is not installed";
        }
        if (!isIrisBackendCompatible()) {
            return "Iris " + irisVersion() + " requires the OpenGL graphics backend";
        }
        return IrisBridge.inactiveReason();
    }

    public static FrameOwnership prepareFrameOwnership() {
        if (!isIrisBridgeActive()) {
            return FrameOwnership.inactive();
        }
        return IrisBridge.prepareFrameOwnership();
    }

    public static boolean installFrameListener(final FrameListener listener) {
        if (!isIrisBridgeActive()) {
            return false;
        }
        return IrisBridge.installFrameListener(listener);
    }

    public static boolean installHostFrameContextProvider(final HostFrameContextProvider provider) {
        if (!isIrisBridgeActive()) {
            return false;
        }
        return IrisBridge.installHostFrameContextProvider(provider);
    }

    public static void clearFrameListener() {
        if (isSupportedIrisPresent()) {
            IrisBridge.clearFrameListener();
        }
    }

    public static void clearHostFrameContextProvider() {
        if (isSupportedIrisPresent()) {
            IrisBridge.clearHostFrameContextProvider();
        }
    }

    private static boolean isIrisBackendCompatible() {
        return !isIrisOpenGlOnly() || isOpenGlBackendActive();
    }

    private static boolean isOpenGlBackendActive() {
        final LumenGpuDevice device = LumenGpu.tryGetDevice();
        return device == null || device.isOpenGl();
    }

    static boolean isVersionAtLeast(final String version, final int minMajor, final int minMinor, final int minPatch) {
        if (version == null || version.isBlank()) {
            return false;
        }
        final String[] parts = version.split("\\.");
        final int[] parsed = new int[3];
        for (int i = 0; i < Math.min(parts.length, 3); i++) {
            final String token = parts[i].trim();
            if (token.isEmpty()) {
                return false;
            }
            try {
                parsed[i] = Integer.parseInt(token);
            } catch (NumberFormatException ignored) {
                return false;
            }
        }
        if (parsed[0] != minMajor) {
            return parsed[0] > minMajor;
        }
        if (parsed[1] != minMinor) {
            return parsed[1] > minMinor;
        }
        return parsed[2] >= minPatch;
    }

    private static String baseVersion(final String version) {
        int end = version.length();
        final int plus = version.indexOf('+');
        if (plus >= 0) {
            end = plus;
        }
        final int dash = version.indexOf('-');
        if (dash >= 0 && dash < end) {
            end = dash;
        }
        return version.substring(0, end);
    }
}
