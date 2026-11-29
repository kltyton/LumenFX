package com.kltyton.lumenfx.client.compat.iris;

import com.kltyton.lumenfx.client.compat.shaderpack.FrameListener;
import com.kltyton.lumenfx.client.compat.shaderpack.FrameOwnership;
import com.kltyton.lumenfx.client.compat.shaderpack.HostFrameContextProvider;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.lang.reflect.Method;
import org.jspecify.annotations.Nullable;

/**
 * Reflection-based Iris / Oculus soft-interop bridge for MC 1.20.1 / 1.21.1 / 26.1.2 OpenGL targets.
 * Detects active shaderpacks and shadow passes safely without a compile-time dependency on Iris/Oculus.
 */
public final class IrisBridge {
    private static volatile boolean initialized;
    private static volatile @Nullable Object irisApi;
    private static volatile @Nullable Method isShaderPackInUseMethod;
    private static volatile @Nullable Method isRenderingShadowPassMethod;

    private IrisBridge() { }

    public static boolean initialize() {
        if (initialized) return irisApi != null;
        initialized = true;
        for (String apiClass : new String[]{
                "net.irisshaders.iris.api.v0.IrisApi",
                "net.coderbot.iris.api.v0.IrisApi"
        }) {
            try {
                Class<?> cls = Class.forName(apiClass);
                Object instance = cls.getMethod("getInstance").invoke(null);
                if (instance != null) {
                    isShaderPackInUseMethod = cls.getMethod("isShaderPackInUse");
                    isRenderingShadowPassMethod = cls.getMethod("isRenderingShadowPass");
                    irisApi = instance;
                    return true;
                }
            } catch (Throwable ignored) {
                // Mod not installed or incompatible API signature; continue checking.
            }
        }
        return false;
    }

    public static boolean isActive() { return irisApi != null; }

    public static boolean isShaderPackInUse() {
        Object api = irisApi;
        Method m = isShaderPackInUseMethod;
        if (api == null || m == null) return false;
        try {
            return Boolean.TRUE.equals(m.invoke(api));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static boolean isRenderingShadowPass() {
        Object api = irisApi;
        Method m = isRenderingShadowPassMethod;
        if (api == null || m == null) return false;
        try {
            return Boolean.TRUE.equals(m.invoke(api));
        } catch (Throwable ignored) {
            return false;
        }
    }

    public static @Nullable LumenGpuTexture activeSceneDepth() { return null; }
    public static String inactiveReason() { return irisApi == null ? "Iris/Oculus not present" : "OpenGL direct bridge"; }
    public static FrameOwnership prepareFrameOwnership() { return FrameOwnership.inactive(); }
    public static boolean installFrameListener(final FrameListener listener) { return true; }
    public static boolean installHostFrameContextProvider(final HostFrameContextProvider provider) { return true; }
    public static void clearFrameListener() { }
    public static void clearHostFrameContextProvider() { }
    public static @Nullable Throwable lastFailure() { return null; }
    public static void shutdown() { }
}
