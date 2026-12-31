package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.buffer.LumenStd140Builder;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.function.Function;
import net.minecraft.resources.Identifier;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3fc;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.system.MemoryStack;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.OptionalDouble;

/**
 * Installs direct LWJGL OpenGL 3.3–4.6 as the active {@link LumenGpu} backend on MC 1.20.1 / 1.21.1 / 26.1.2.
 * Delegates only tiny MC-version hooks (render-thread check, resource loading, main FBO IDs) to {@link HostHooks}.
 */
public final class DirectGlLumenGpuBackend implements LumenGpu.Backend {
    public interface HostHooks {
        boolean isOnRenderThread();
        @Nullable String loadTextResource(Identifier resourceLocation);
        LumenRenderTarget wrapMainRenderTarget();
        default LumenRenderTarget wrapMcRenderTarget(Object mcRenderTarget) {
            return wrapMainRenderTarget();
        }
        default int mcTextureGlId(Object mcTexture) { return 0; }
        default int mcTextureWidth(Object mcTexture) { return 1; }
        default int mcTextureHeight(Object mcTexture) { return 1; }
    }

    private final HostHooks host;
    private final DirectGlDevice device;
    private final LumenShaderSource shaderSource;
    private final Queue<Runnable> fencedTasks = new ConcurrentLinkedQueue<>();
    private @Nullable LumenGpuBufferSlice currentProjection;
    private LumenProjectionType currentProjectionType = LumenProjectionType.PERSPECTIVE;
    private @Nullable LumenGpuBufferSlice currentShaderFog;
    private @Nullable LumenGpuBufferSlice currentGlobalSettings;
    private final Matrix4f currentModelView = new Matrix4f();
    private final LumenScissorState scissorState = new LumenScissorState();

    public DirectGlLumenGpuBackend(HostHooks host) {
        this.host = host;
        Function<Identifier, @Nullable String> textLoader = id -> {
            String fromHost = host.loadTextResource(id);
            if (fromHost != null) return fromHost;
            return loadFromClasspath(id);
        };
        this.shaderSource = shaderSource(textLoader);
        this.device = new DirectGlDevice(this.shaderSource, textLoader);
    }

    // MaterialVertexShaders and other source transforms run before pipeline compilation.
    // Expand against the physical resource here, leaving pipeline defines for the final variant.
    static LumenShaderSource shaderSource(Function<Identifier, @Nullable String> textLoader) {
        return (id, type) -> {
            String ext = type == LumenShaderType.VERTEX ? ".vsh" : ".fsh";
            String path = id.getPath().startsWith("shaders/") ? id.getPath() : "shaders/" + id.getPath();
            if (!path.endsWith(ext)) path = path + ext;
            Identifier resource = Identifier.fromNamespaceAndPath(id.getNamespace(), path);
            String raw = type == LumenShaderType.FRAGMENT && LumenLegacyFragmentShaders.isCustomShader(id)
                    ? LumenLegacyFragmentShaders.getCustomShader(id) : null;
            if (raw == null) raw = textLoader.apply(resource);
            if (raw == null) return null;
            if (type == LumenShaderType.FRAGMENT) raw = LumenLegacyFragmentShaders.wrapIfLegacySnippet(id, raw);
            return DirectGlShaderPreprocessor.resolveImports(raw, resource, textLoader);
        };
    }

    public void beginFrame() {
        device.beginFrame();
        drainFencedTasks();
    }

    public void drainFencedTasks() {
        Runnable task;
        while ((task = fencedTasks.poll()) != null) {
            task.run();
        }
    }

    public void setShaderFog(@Nullable LumenGpuBufferSlice fog) {
        this.currentShaderFog = fog;
    }

    public DirectGlDevice directDevice() {
        return device;
    }

    @Override
    public void assertOnRenderThread() {
        if (!host.isOnRenderThread()) {
            throw new IllegalStateException("LumenGpu called off render thread");
        }
    }

    @Override public boolean isOnRenderThread() { return host.isOnRenderThread(); }
    @Override public LumenGpuDevice getDevice() { return device; }

    @Override
    public void queueFencedTask(Runnable task) {
        fencedTasks.add(task);
    }

    @Override public @Nullable LumenGpuBufferSlice getShaderFog() { return currentShaderFog; }
    @Override public LumenShaderSource defaultShaderSource() { return shaderSource; }
    @Override public LumenRenderTarget mainRenderTarget() { return host.wrapMainRenderTarget(); }
    @Override public LumenRenderTarget wrapMcRenderTarget(Object mcRenderTarget) {
        if (mcRenderTarget instanceof LumenRenderTarget rt) return rt;
        return host.wrapMcRenderTarget(mcRenderTarget);
    }

    private @Nullable DirectGlSampler defaultMcSampler;

    @Override
    public LumenGpuTextureView mcTextureView(Object mcTexture) {
        int glId = host.mcTextureGlId(mcTexture);
        int w = Math.max(1, host.mcTextureWidth(mcTexture));
        int h = Math.max(1, host.mcTextureHeight(mcTexture));
        DirectGlTexture tex = DirectGlTexture.adopt(glId, GL11C.GL_TEXTURE_2D, "mc_texture_" + glId,
                LumenGpuTexture.USAGE_TEXTURE_BINDING,
                LumenGpuFormat.RGBA8_UNORM, w, h, 1, 1, false, null);
        return new DirectGlTextureView(tex, 0, 1);
    }

    @Override
    public LumenGpuSampler mcTextureSampler(Object mcTexture) {
        if (defaultMcSampler == null) {
            defaultMcSampler = (DirectGlSampler) device.createSampler(
                    LumenAddressMode.REPEAT,
                    LumenAddressMode.REPEAT,
                    LumenFilterMode.LINEAR,
                    LumenFilterMode.LINEAR,
                    1, OptionalDouble.of(0.0));
        }
        return defaultMcSampler;
    }

    @Override
    public LumenGpuTextureView wrapNativeTextureView(Object nativeView) {
        if (nativeView instanceof LumenGpuTextureView v) return v;
        throw new UnsupportedOperationException("DirectGL backend cannot wrap foreign view: " + nativeView);
    }
    @Override public @Nullable LumenGpuBufferSlice getProjectionMatrixBuffer() { return currentProjection; }
    @Override public LumenProjectionType getProjectionType() { return currentProjectionType; }

    @Override
    public void setProjectionMatrix(LumenGpuBufferSlice buffer, LumenProjectionType type) {
        this.currentProjection = buffer;
        this.currentProjectionType = type;
    }

    @Override public @Nullable LumenGpuBufferSlice getGlobalSettingsUniform() { return currentGlobalSettings; }

    @Override
    public void setGlobalSettingsUniform(@Nullable LumenGpuBufferSlice globals) {
        this.currentGlobalSettings = globals;
    }

    @Override
    public void bindDefaultUniforms(LumenRenderPass pass) {
        if (currentProjection != null) pass.setUniform("Projection", currentProjection);
        if (currentShaderFog != null) pass.setUniform("Fog", currentShaderFog);
        if (currentGlobalSettings != null) pass.setUniform("Globals", currentGlobalSettings);
    }

    public void setModelViewMatrix(Matrix4fc modelView) {
        this.currentModelView.set(modelView);
    }

    @Override
    public Matrix4f getModelViewMatrixCopy() {
        return new Matrix4f(currentModelView);
    }

    @Override
    public LumenScissorState getScissorStateForRenderTypeDraws() {
        return scissorState;
    }

    @Override
    public LumenGpuBufferSlice writeDynamicTransform(Matrix4fc modelView, Vector4fc colorModulator,
                                                     Vector3fc modelOffset, Matrix4fc textureMatrix) {
        int align = device.getDeviceInfo().limits().minUniformOffsetAlignment();
        try (MemoryStack stack = MemoryStack.stackPush()) {
            var buf = LumenStd140Builder.onStack(stack, 176)
                    .putMat4f(modelView)
                    .putVec4(colorModulator)
                    .putVec3(modelOffset)
                    .putMat4f(textureMatrix)
                    .get();
            return device.transientMemory().uploadGpu(buf, align, LumenGpuBuffer.USAGE_UNIFORM);
        }
    }

    @Override
    public void deleteGlTexture(int glTextureId) {
        if (glTextureId != 0) {
            GL11C.glDeleteTextures(glTextureId);
        }
    }

    private static @Nullable String loadFromClasspath(Identifier id) {
        String resourcePath = "/assets/" + id.getNamespace() + "/" + id.getPath();
        try (InputStream in = DirectGlLumenGpuBackend.class.getResourceAsStream(resourcePath)) {
            if (in == null) return null;
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException ignored) {
            return null;
        }
    }
}
