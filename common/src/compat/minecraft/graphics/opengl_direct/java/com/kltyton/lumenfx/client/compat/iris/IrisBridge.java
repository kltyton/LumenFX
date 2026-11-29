package com.kltyton.lumenfx.client.compat.iris;

import com.kltyton.lumenfx.client.compat.shaderpack.FrameListener;
import com.kltyton.lumenfx.client.compat.shaderpack.FrameOwnership;
import com.kltyton.lumenfx.client.compat.shaderpack.HostFrameContextProvider;
import com.kltyton.lumenfx.client.compat.shaderpack.ShaderpackInteropCapabilities;
import com.kltyton.lumenfx.gpu.gl.DirectGlTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;

/**
 * Reflection-based Iris / Oculus conditional soft-interop bridge for MC 1.20.1 / 1.21.1 / 26.1.2 OpenGL targets.
 *
 * <p>Detects Iris ({@code net.irisshaders.iris}) or Oculus ({@code net.coderbot.iris}) without any compile-time
 * dependency. When installed and a shaderpack is active, skips shadow passes cleanly and adopts the active
 * Iris/Oculus scene depth GL texture via {@link DirectGlTexture#adopt} so soft particles, depth collisions,
 * and screen-space refraction work seamlessly under shaderpacks.</p>
 */
public final class IrisBridge {
    private static volatile boolean initialized;
    private static volatile @Nullable Object irisApi;
    private static volatile String providerName = "None";
    private static volatile @Nullable Method isShaderPackInUseMethod;
    private static volatile @Nullable Method isRenderingShadowPassMethod;
    private static volatile @Nullable Method getPipelineManagerMethod;
    private static volatile @Nullable Method getPipelineNullableMethod;
    private static volatile @Nullable Throwable lastFailure;

    // Cached adopted GL depth wrapper (rebuilt only if GL texture ID or dimensions change)
    private static volatile @Nullable DirectGlTexture cachedDepthTexture;
    private static volatile int cachedDepthGlId = -1;
    private static volatile int cachedDepthWidth = -1;
    private static volatile int cachedDepthHeight = -1;

    private IrisBridge() { }

    public static boolean initialize() {
        if (initialized) return irisApi != null;
        initialized = true;
        String[][] candidates = {
                {"Iris", "net.irisshaders.iris.api.v0.IrisApi", "net.irisshaders.iris.Iris"},
                {"Oculus", "net.coderbot.iris.api.v0.IrisApi", "net.coderbot.iris.Iris"}
        };
        for (String[] entry : candidates) {
            try {
                Class<?> apiCls = Class.forName(entry[1]);
                Object instance = apiCls.getMethod("getInstance").invoke(null);
                if (instance != null) {
                    isShaderPackInUseMethod = apiCls.getMethod("isShaderPackInUse");
                    isRenderingShadowPassMethod = apiCls.getMethod("isRenderingShadowPass");
                    irisApi = instance;
                    providerName = entry[0];
                    probePipelineAccessors(entry[2]);
                    return true;
                }
            } catch (Throwable ignored) {
                // Mod not installed or incompatible API signature; try next candidate.
            }
        }
        return false;
    }

    private static void probePipelineAccessors(String irisMainClass) {
        try {
            Class<?> irisCls = Class.forName(irisMainClass);
            Method pmMethod = irisCls.getMethod("getPipelineManager");
            Object pm = pmMethod.invoke(null);
            if (pm != null) {
                Method getPipe = pm.getClass().getMethod("getPipelineNullable");
                getPipelineManagerMethod = pmMethod;
                getPipelineNullableMethod = getPipe;
            }
        } catch (Throwable ignored) {
            // Optional depth-buffer reflection unavailable on this Iris/Oculus build; keep basic API active.
        }
    }

    public static boolean isActive() { return irisApi != null; }

    public static boolean isShaderPackInUse() {
        Object api = irisApi;
        Method m = isShaderPackInUseMethod;
        if (api == null || m == null) return false;
        try {
            return Boolean.TRUE.equals(m.invoke(api));
        } catch (Throwable t) {
            lastFailure = t;
            return false;
        }
    }

    public static boolean isRenderingShadowPass() {
        Object api = irisApi;
        Method m = isRenderingShadowPassMethod;
        if (api == null || m == null) return false;
        try {
            return Boolean.TRUE.equals(m.invoke(api));
        } catch (Throwable t) {
            lastFailure = t;
            return false;
        }
    }

    public static @Nullable LumenGpuTexture activeSceneDepth() {
        if (!isShaderPackInUse() || getPipelineManagerMethod == null || getPipelineNullableMethod == null) {
            return null;
        }
        try {
            Object pm = getPipelineManagerMethod.invoke(null);
            if (pm == null) return null;
            Object pipeline = getPipelineNullableMethod.invoke(pm);
            if (pipeline == null) return null;
            Object renderTargets = extractRenderTargets(pipeline);
            if (renderTargets == null) return null;

            Object depthObj = invokeNoArg(renderTargets, "getDepthTexture");
            int glId = extractGlTextureId(depthObj);
            if (glId <= 0) return null;

            int width = Math.max(1, extractInt(renderTargets, "getCurrentWidth", 1));
            int height = Math.max(1, extractInt(renderTargets, "getCurrentHeight", 1));
            DirectGlTexture existing = cachedDepthTexture;
            if (existing != null && cachedDepthGlId == glId
                    && cachedDepthWidth == width && cachedDepthHeight == height) {
                return existing;
            }
            DirectGlTexture adopted = DirectGlTexture.adopt(
                    glId, GL11C.GL_TEXTURE_2D, "iris_scene_depth_" + glId,
                    LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_COPY_SRC,
                    LumenGpuFormat.D32_FLOAT, width, height, 1, 1, false, null
            );
            cachedDepthTexture = adopted;
            cachedDepthGlId = glId;
            cachedDepthWidth = width;
            cachedDepthHeight = height;
            return adopted;
        } catch (Throwable t) {
            lastFailure = t;
            return null;
        }
    }

    public static ShaderpackInteropCapabilities capabilities() {
        if (!isActive()) {
            return ShaderpackInteropCapabilities.NONE;
        }
        boolean inUse = isShaderPackInUse();
        boolean hasDepth = inUse && getPipelineManagerMethod != null && getPipelineNullableMethod != null;
        return new ShaderpackInteropCapabilities(
                true,
                providerName,
                inUse,
                hasDepth,
                false,
                false,
                isRenderingShadowPass()
        );
    }

    public static String inactiveReason() {
        return irisApi == null ? "Iris/Oculus not present" : (providerName + " OpenGL direct conditional bridge");
    }

    public static FrameOwnership prepareFrameOwnership() { return FrameOwnership.inactive(); }
    public static boolean installFrameListener(final FrameListener listener) { return true; }
    public static boolean installHostFrameContextProvider(final HostFrameContextProvider provider) { return true; }
    public static void clearFrameListener() { }
    public static void clearHostFrameContextProvider() { }
    public static @Nullable Throwable lastFailure() { return lastFailure; }

    public static void shutdown() {
        cachedDepthTexture = null;
        cachedDepthGlId = -1;
        cachedDepthWidth = -1;
        cachedDepthHeight = -1;
    }

    private static @Nullable Object extractRenderTargets(Object pipeline) {
        Object viaGetter = invokeNoArg(pipeline, "getRenderTargets");
        if (viaGetter != null) return viaGetter;
        Class<?> cls = pipeline.getClass();
        while (cls != null && cls != Object.class) {
            try {
                Field f = cls.getDeclaredField("renderTargets");
                f.setAccessible(true);
                return f.get(pipeline);
            } catch (NoSuchFieldException ignored) {
                cls = cls.getSuperclass();
            } catch (Throwable ignored) {
                return null;
            }
        }
        return null;
    }

    private static int extractGlTextureId(@Nullable Object depthObj) {
        if (depthObj == null) return 0;
        if (depthObj instanceof Number n) return n.intValue();
        int id = extractInt(depthObj, "getTextureId", 0);
        if (id > 0) return id;
        return extractInt(depthObj, "getId", 0);
    }

    private static @Nullable Object invokeNoArg(Object target, String methodName) {
        try {
            Method m = target.getClass().getMethod(methodName);
            return m.invoke(target);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static int extractInt(Object target, String methodName, int fallback) {
        Object res = invokeNoArg(target, methodName);
        return res instanceof Number n ? n.intValue() : fallback;
    }
}
