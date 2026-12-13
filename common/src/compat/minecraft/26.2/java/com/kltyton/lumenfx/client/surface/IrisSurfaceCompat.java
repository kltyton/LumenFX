package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceBridge;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackCompat;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceAlbedoTexture;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Classload-safe guard bridging the core entity surface runtime to optional Iris PBR delivery.
 * Never loads {@code net.irisshaders.*} classes unless Iris is actually installed.
 */
public final class IrisSurfaceCompat {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/SurfaceCompat");
    private static volatile boolean loggedInitFailure;

    private IrisSurfaceCompat() { }

    public static boolean isIrisPresent() {
        return ShaderpackCompat.isSupportedIrisPresent() && IrisBridge.isActive();
    }

    public static boolean isShaderPackInUse() {
        return isIrisPresent() && IrisBridge.isShaderPackInUse();
    }

    public static boolean isRenderingShadowPass() {
        return isIrisPresent() && IrisBridge.isRenderingShadowPass();
    }

    public static boolean hasPerFragmentIrisPrograms() {
        if (!isIrisPresent()) {
            return false;
        }
        try {
            return IrisEntitySurfaceProgram.hasPatchedEntityPrograms();
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static void beginFrame(long frameId) {
        if (!isIrisPresent()) {
            return;
        }
        try {
            IrisEntitySurfaceProgram.beginFrame(frameId);
        } catch (Throwable ignored) {
        }
    }

    public static void ensureRegistered() {
        if (!isIrisPresent()) {
            return;
        }
        try {
            IrisEntitySurfaceBridge.ensureRegistered();
        } catch (Throwable t) {
            if (!loggedInitFailure) {
                loggedInitFailure = true;
                LOGGER.warn("Failed to register Iris PBR loader for dynamic entity surfaces: {}", t.getMessage());
            }
        }
    }

    public static void primeSlot(DynamicSurfaceAlbedoTexture albedoTexture, int albedoGlId) {
        if (!isIrisPresent() || albedoGlId <= 0) {
            return;
        }
        try {
            IrisEntitySurfaceBridge.primeSlot(albedoTexture, albedoGlId);
        } catch (Throwable ignored) {
        }
    }

    public static void onDeleteTexture(int glId) {
        if (!isIrisPresent() || glId <= 0) {
            return;
        }
        try {
            IrisEntitySurfaceBridge.onDeleteTexture(glId);
        } catch (Throwable ignored) {
        }
    }
}
