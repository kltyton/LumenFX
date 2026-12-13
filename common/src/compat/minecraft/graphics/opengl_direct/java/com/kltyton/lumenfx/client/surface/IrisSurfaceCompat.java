package com.kltyton.lumenfx.client.surface;

import com.kltyton.lumenfx.client.compat.iris.IrisBridge;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceBridge;
import com.kltyton.lumenfx.client.compat.iris.surface.IrisEntitySurfaceProgram;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceAlbedoTexture;
import com.kltyton.lumenfx.platform.LumenPlatform;
import net.irisshaders.iris.api.v0.IrisApi;

/** Direct optional-Iris API surface bridge, loaded only after loader mod-presence checks. */
public final class IrisSurfaceCompat {
    private IrisSurfaceCompat() { }

    public static boolean isIrisPresent() {
        return LumenPlatform.isModLoaded("iris") || LumenPlatform.isModLoaded("oculus");
    }

    public static boolean isShaderPackInUse() {
        return isIrisPresent() && IrisApi.getInstance().isShaderPackInUse();
    }

    public static boolean isRenderingShadowPass() {
        return isIrisPresent() && IrisApi.getInstance().isRenderingShadowPass();
    }

    public static boolean hasPerFragmentIrisPrograms() {
        return isShaderPackInUse() && IrisEntitySurfaceProgram.hasPatchedEntityPrograms();
    }

    public static void beginFrame(long frameId) {
        if (isIrisPresent()) IrisEntitySurfaceProgram.beginFrame(frameId);
    }

    public static void ensureRegistered() {
        if (isIrisPresent()) IrisEntitySurfaceBridge.ensureRegistered();
    }

    public static void primeSlot(DynamicSurfaceAlbedoTexture texture, int glId) {
        if (isIrisPresent() && glId > 0) IrisEntitySurfaceBridge.primeSlot(texture, glId);
    }

    public static void onDeleteTexture(int glId) {
        if (isIrisPresent() && glId > 0) IrisEntitySurfaceBridge.onDeleteTexture(glId);
    }
}
