package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.buffer.LumenAutoIndexBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenPrimitiveTopology;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.kltyton.lumenfx.gpu.texture.LumenSamplerCache;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/**
 * Global static entry point for LumenFX's unified GPU Hardware Abstraction Layer.
 * Backed by {@code Blaze3dLumenGpu} on MC 26.2/26.3 (Vulkan + OpenGL + RenderPearl) and
 * {@code DirectGlLumenGpu} on MC 1.20.1 / 1.21.1 / 26.1.2 (direct LWJGL OpenGL 3.3–4.6).
 */
public final class LumenGpu {
    public interface Backend {
        void assertOnRenderThread();
        boolean isOnRenderThread();
        LumenGpuDevice getDevice();
        default @Nullable LumenGpuDevice tryGetDevice() {
            try { return getDevice(); } catch (RuntimeException ignored) { return null; }
        }
        void queueFencedTask(Runnable task);
        @Nullable LumenGpuBufferSlice getShaderFog();
        void setShaderFog(@Nullable LumenGpuBufferSlice fog);
        LumenShaderSource defaultShaderSource();
        LumenRenderTarget mainRenderTarget();
        default @Nullable LumenGpuTextureView outputColorTextureOverride() { return null; }
        default @Nullable LumenGpuTextureView outputDepthTextureOverride() { return null; }
        @Nullable LumenGpuBufferSlice getProjectionMatrixBuffer();
        LumenProjectionType getProjectionType();
        void setProjectionMatrix(LumenGpuBufferSlice buffer, LumenProjectionType type);
        @Nullable LumenGpuBufferSlice getGlobalSettingsUniform();
        void setGlobalSettingsUniform(@Nullable LumenGpuBufferSlice globals);
        void bindDefaultUniforms(LumenRenderPass pass);
        LumenGpuBufferSlice writeDynamicTransform(Matrix4fc modelView, Vector4fc colorModulator,
                                                  Vector3fc modelOffset, Matrix4fc textureMatrix);
        Matrix4f getModelViewMatrixCopy();
        LumenScissorState getScissorStateForRenderTypeDraws();
        void deleteGlTexture(int glTextureId);
        default @Nullable LumenRenderTarget wrapMcRenderTarget(@Nullable Object mcRenderTarget) {
            if (mcRenderTarget == null) return null;
            if (mcRenderTarget instanceof LumenRenderTarget rt) return rt;
            throw new UnsupportedOperationException("wrapMcRenderTarget not implemented for " + mcRenderTarget.getClass());
        }
        default LumenGpuTextureView mcTextureView(Object mcAbstractTexture) {
            throw new UnsupportedOperationException("mcTextureView not implemented");
        }
        default LumenGpuSampler mcTextureSampler(Object mcAbstractTexture) {
            throw new UnsupportedOperationException("mcTextureSampler not implemented");
        }
        default LumenGpuTextureView wrapNativeTextureView(Object nativeView) {
            if (nativeView instanceof LumenGpuTextureView view) return view;
            throw new UnsupportedOperationException("wrapNativeTextureView not implemented");
        }
    }

    private static volatile @Nullable Backend backend;
    private static final LumenDynamicUniforms DYNAMIC_UNIFORMS = new LumenDynamicUniforms();
    private static final LumenSamplerCache SAMPLER_CACHE = new LumenSamplerCache();
    private static final Map<LumenPrimitiveTopology, LumenAutoIndexBuffer> SEQUENTIAL_BUFFERS =
            new EnumMap<>(LumenPrimitiveTopology.class);

    private LumenGpu() { }

    public static void install(Backend impl) {
        backend = Objects.requireNonNull(impl, "backend");
    }

    public static boolean isInstalled() {
        return backend != null;
    }

    public static Backend backend() {
        Backend current = backend;
        if (current == null) {
            LumenGpuBootstrap.ensureInstalled();
            current = backend;
            if (current == null) {
                throw new IllegalStateException("LumenGpu backend has not been initialized yet");
            }
        }
        return current;
    }

    public static void assertOnRenderThread() { backend().assertOnRenderThread(); }
    public static boolean isOnRenderThread() { return backend().isOnRenderThread(); }
    public static LumenGpuDevice getDevice() { return backend().getDevice(); }
    public static @Nullable LumenGpuDevice tryGetDevice() {
        Backend current = backend;
        return current == null ? null : current.tryGetDevice();
    }
    public static void queueFencedTask(Runnable task) { backend().queueFencedTask(task); }
    public static @Nullable LumenGpuBufferSlice getShaderFog() { return backend().getShaderFog(); }
    public static void setShaderFog(@Nullable LumenGpuBufferSlice fog) { backend().setShaderFog(fog); }
    public static LumenShaderSource defaultShaderSource() { return backend().defaultShaderSource(); }
    public static LumenRenderTarget mainRenderTarget() { return backend().mainRenderTarget(); }
    public static @Nullable LumenGpuTextureView outputColorTextureOverride() { return backend().outputColorTextureOverride(); }
    public static @Nullable LumenGpuTextureView outputDepthTextureOverride() { return backend().outputDepthTextureOverride(); }
    public static @Nullable LumenGpuBufferSlice getProjectionMatrixBuffer() { return backend().getProjectionMatrixBuffer(); }
    public static LumenProjectionType getProjectionType() { return backend().getProjectionType(); }
    public static void setProjectionMatrix(LumenGpuBufferSlice buffer, LumenProjectionType type) {
        backend().setProjectionMatrix(buffer, type);
    }
    public static @Nullable LumenGpuBufferSlice getGlobalSettingsUniform() { return backend().getGlobalSettingsUniform(); }
    public static void setGlobalSettingsUniform(@Nullable LumenGpuBufferSlice globals) {
        backend().setGlobalSettingsUniform(globals);
    }
    public static void bindDefaultUniforms(LumenRenderPass pass) { backend().bindDefaultUniforms(pass); }
    public static LumenDynamicUniforms getDynamicUniforms() { return DYNAMIC_UNIFORMS; }
    public static LumenSamplerCache getSamplerCache() { return SAMPLER_CACHE; }
    public static LumenAutoIndexBuffer getSequentialBuffer(LumenPrimitiveTopology topology) {
        return SEQUENTIAL_BUFFERS.computeIfAbsent(topology, LumenAutoIndexBuffer::new);
    }
    public static LumenGpuBufferSlice writeDynamicTransform(Matrix4fc modelView, Vector4fc colorModulator,
                                                            Vector3fc modelOffset, Matrix4fc textureMatrix) {
        return backend().writeDynamicTransform(modelView, colorModulator, modelOffset, textureMatrix);
    }
    public static Matrix4f getModelViewMatrixCopy() { return backend().getModelViewMatrixCopy(); }
    public static LumenScissorState getScissorStateForRenderTypeDraws() {
        return backend().getScissorStateForRenderTypeDraws();
    }
    public static void deleteGlTexture(int glTextureId) { backend().deleteGlTexture(glTextureId); }
    public static @Nullable LumenRenderTarget wrapMcRenderTarget(@Nullable Object mcRenderTarget) {
        return backend().wrapMcRenderTarget(mcRenderTarget);
    }
    public static LumenGpuTextureView mcTextureView(Object mcAbstractTexture) {
        return backend().mcTextureView(mcAbstractTexture);
    }
    public static LumenGpuSampler mcTextureSampler(Object mcAbstractTexture) {
        return backend().mcTextureSampler(mcAbstractTexture);
    }
    public static LumenGpuTextureView wrapNativeTextureView(Object nativeView) {
        return backend().wrapNativeTextureView(nativeView);
    }

    public static void releaseSharedCaches() {
        SAMPLER_CACHE.close();
        for (LumenAutoIndexBuffer buf : SEQUENTIAL_BUFFERS.values()) {
            buf.close();
        }
        SEQUENTIAL_BUFFERS.clear();
    }
}
