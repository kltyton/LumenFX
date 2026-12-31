package com.kltyton.lumenfx.gpu.gl;

import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenDeviceInfo;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompiledPipeline;
import com.kltyton.lumenfx.client.render.diagnostic.PipelinePrewarmTrace;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import java.nio.ByteBuffer;
import java.util.IdentityHashMap;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.Set;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.EXTTextureFilterAnisotropic;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL20C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL31C;
import org.lwjgl.opengl.GLCapabilities;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderType;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL21C;

/** Direct LWJGL OpenGL 3.3–4.6 implementation of {@link LumenGpuDevice} for MC 1.20.1 / 1.21.1 / 26.1.2. */
public final class DirectGlDevice implements LumenGpuDevice {
    private final LumenShaderSource defaultShaderSource;
    private final Function<Identifier, @Nullable String> includeResolver;
    private final DirectGlFramebufferCache framebufferCache = new DirectGlFramebufferCache();
    private final DirectGlTransientMemory transientMemory = new DirectGlTransientMemory();
    private final DirectGlCommandEncoder encoder = new DirectGlCommandEncoder(this);
    private final Map<LumenRenderPipeline, DirectGlCompiledPipeline> compiledPipelines = new IdentityHashMap<>();
    private @Nullable LumenDeviceInfo cachedInfo;
    private int sharedVao;
    private boolean hostDepthReversedZ;

    public DirectGlDevice(LumenShaderSource defaultShaderSource, Function<Identifier, @Nullable String> includeResolver) {
        this.defaultShaderSource = defaultShaderSource;
        this.includeResolver = includeResolver;
    }

    public boolean isHostDepthReversedZ() { return hostDepthReversedZ; }
    public void setHostDepthReversedZ(boolean reversedZ) { this.hostDepthReversedZ = reversedZ; }

    public DirectGlFramebufferCache framebufferCache() { return framebufferCache; }
    public DirectGlTransientMemory transientMemory() { return transientMemory; }

    public void invalidateFramebuffers() {
        framebufferCache.clear();
    }

    int sharedVao() {
        if (sharedVao == 0) {
            sharedVao = GL30C.glGenVertexArrays();
        }
        return sharedVao;
    }

    public void beginFrame() {
        transientMemory.advanceFrame();
    }

    @Override public boolean isOpenGl() { return true; }
    @Override public boolean isVulkan() { return false; }

    @Override
    public LumenDeviceInfo getDeviceInfo() {
        if (cachedInfo != null) return cachedInfo;
        GLCapabilities caps = GL.getCapabilities();
        String renderer = GL11C.glGetString(GL11C.GL_RENDERER);
        String vendor = GL11C.glGetString(GL11C.GL_VENDOR);
        String version = GL11C.glGetString(GL11C.GL_VERSION);
        int maxTex = Math.max(2048, GL11C.glGetInteger(GL11C.GL_MAX_TEXTURE_SIZE));
        int uboAlign = Math.max(16, GL11C.glGetInteger(GL31C.GL_UNIFORM_BUFFER_OFFSET_ALIGNMENT));
        int maxColorAtt = Math.max(4, GL11C.glGetInteger(GL30C.GL_MAX_COLOR_ATTACHMENTS));
        int maxAniso = (caps.OpenGL46 || caps.GL_EXT_texture_filter_anisotropic)
                ? Math.max(1, (int) GL11C.glGetFloat(EXTTextureFilterAnisotropic.GL_MAX_TEXTURE_MAX_ANISOTROPY_EXT))
                : 1;
        boolean indirect = caps.OpenGL40 || caps.GL_ARB_draw_indirect;
        boolean multiIndirect = caps.OpenGL43 || caps.GL_ARB_multi_draw_indirect;
        boolean baseInstance = caps.OpenGL42 || caps.GL_ARB_base_instance;
        boolean persistent = caps.OpenGL44 || caps.GL_ARB_buffer_storage;
        boolean drawParams = caps.OpenGL46 || caps.GL_ARB_shader_draw_parameters;
        cachedInfo = new LumenDeviceInfo(
                renderer != null ? renderer : "OpenGL",
                vendor != null ? vendor : "Unknown",
                version != null ? version : "3.3",
                false,
                "OpenGL",
                1.0f,
                new LumenDeviceInfo.Limits(maxAniso, uboAlign, maxTex, 512L * 1024L * 1024L, 1024, maxColorAtt),
                new LumenDeviceInfo.Features(drawParams, true, true, multiIndirect, indirect, baseInstance, persistent),
                Set.of()
        );
        return cachedInfo;
    }

    @Override
    public LumenCommandEncoder createCommandEncoder() {
        return encoder;
    }

    @Override
    public LumenGpuSampler createSampler(LumenAddressMode addressU, LumenAddressMode addressV,
                                         LumenFilterMode minFilter, LumenFilterMode magFilter,
                                         int maxAnisotropy, OptionalDouble maxLod) {
        return new DirectGlSampler(addressU, addressV, minFilter, magFilter, maxAnisotropy, maxLod);
    }

    @Override
    public LumenGpuTexture createTexture(@Nullable Supplier<String> label, int usage, LumenGpuFormat format,
                                         int width, int height, int depthOrLayers, int mipLevels) {
        return DirectGlTexture.createOwned(label != null ? label.get() : null, usage, format, width, height, depthOrLayers, mipLevels);
    }

    @Override
    public LumenGpuTexture adoptGlTexture(int glId, int glTarget, @Nullable String label, int usage,
                                          @Nullable LumenGpuFormat format, int width, int height,
                                          int depthOrLayers, int mipLevels, boolean owned,
                                          @Nullable Object storageMetadata) {
        return DirectGlTexture.adopt(glId, glTarget, label, usage, format, width, height, depthOrLayers, mipLevels, owned, storageMetadata);
    }

    @Override
    public LumenGpuTextureView createTextureView(LumenGpuTexture texture) {
        return createTextureView(texture, 0, texture.getMipLevels());
    }

    @Override
    public LumenGpuTextureView createTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels) {
        return new DirectGlTextureView((DirectGlTexture) texture, baseMipLevel, mipLevels);
    }

    @Override
    public LumenGpuTextureView createSrgbTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels, boolean cube) {
        DirectGlTexture glTex = (DirectGlTexture) texture;
        GLCapabilities caps = GL.getCapabilities();
        if (DirectGlDispatch.textureViewRoute(caps) == DirectGlDispatch.Route.FALLBACK) {
            throw new UnsupportedOperationException("sRGB storage view requires OpenGL 4.3 or GL_ARB_texture_view");
        }
        int id = GL11C.glGenTextures();
        try {
            while (GL11C.glGetError() != GL11C.GL_NO_ERROR) { }
            DirectGlDispatch.textureView(
                    caps,
                    id,
                    cube ? GL13C.GL_TEXTURE_CUBE_MAP : GL11C.GL_TEXTURE_2D,
                    glTex.glHandle(),
                    GL21C.GL_SRGB8_ALPHA8,
                    baseMipLevel,
                    mipLevels,
                    0,
                    cube ? 6 : 1
            );
            int error = GL11C.glGetError();
            if (error != GL11C.GL_NO_ERROR) {
                throw new IllegalStateException("sRGB storage view creation failed: " + error);
            }
            return new DirectGlTextureView(glTex, baseMipLevel, mipLevels, 0, -1, false, true, id);
        } catch (RuntimeException | Error failure) {
            GL11C.glDeleteTextures(id);
            throw failure;
        }
    }

    @Override
    public LumenGpuTextureView createLayerTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels, int layer) {
        DirectGlTexture glTex = (DirectGlTexture) texture;
        GLCapabilities caps = GL.getCapabilities();
        if (DirectGlDispatch.textureViewRoute(caps) == DirectGlDispatch.Route.FALLBACK) {
            throw new UnsupportedOperationException("OpenGL image layer view requires OpenGL 4.3 or GL_ARB_texture_view");
        }
        int id = GL11C.glGenTextures();
        try {
            while (GL11C.glGetError() != GL11C.GL_NO_ERROR) { }
            DirectGlDispatch.textureView(
                    caps,
                    id,
                    GL11C.GL_TEXTURE_2D,
                    glTex.glHandle(),
                    glTex.getFormat().glInternalFormat(),
                    0,
                    glTex.getMipLevels(),
                    layer,
                    1
            );
            int error = GL11C.glGetError();
            if (error != GL11C.GL_NO_ERROR) {
                throw new IllegalStateException("OpenGL image layer view creation failed: " + error);
            }
            return new DirectGlTextureView(glTex, baseMipLevel, mipLevels, baseMipLevel, layer, false, false, id);
        } catch (RuntimeException | Error failure) {
            GL11C.glDeleteTextures(id);
            throw failure;
        }
    }

    @Override
    public LumenGpuTextureView createArrayTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels) {
        return new DirectGlTextureView((DirectGlTexture) texture, baseMipLevel, mipLevels, baseMipLevel, -1, true, false, 0);
    }

    @Override
    public LumenGpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, long size) {
        return new DirectGlBuffer(usage, size, null);
    }

    @Override
    public LumenGpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, ByteBuffer initialData) {
        return new DirectGlBuffer(usage, initialData.remaining(), initialData);
    }

    @Override
    public LumenRenderTarget createTextureTarget(@Nullable String label, int width, int height,
                                                 boolean useDepth, LumenGpuFormat colorFormat) {
        return DirectGlRenderTarget.createOwned(label, width, height, useDepth, colorFormat);
    }

    @Override
    public LumenCompiledPipeline precompilePipeline(LumenRenderPipeline pipeline) {
        return precompilePipeline(pipeline, defaultShaderSource);
    }

    @Override
    public LumenCompiledPipeline precompilePipeline(LumenRenderPipeline pipeline, LumenShaderSource shaderSource) {
        if (PipelinePrewarmTrace.ENABLED) {
            return PipelinePrewarmTrace.measure(() -> precompilePipelineMeasured(pipeline, shaderSource));
        }
        return precompilePipelineMeasured(pipeline, shaderSource);
    }

    private DirectGlCompiledPipeline precompilePipelineMeasured(LumenRenderPipeline pipeline, LumenShaderSource shaderSource) {
        DirectGlCompiledPipeline existing = compiledPipelines.get(pipeline);
        if (existing != null && existing.isValid()) {
            return existing;
        }
        LumenShaderSource adapted = (id, type) -> {
            if (type == LumenShaderType.FRAGMENT
                    && LumenLegacyFragmentShaders.isCustomShader(id)) {
                String custom = LumenLegacyFragmentShaders.getCustomShader(id);
                if (custom != null) return custom;
            }
            String src = shaderSource.get(id, type);
            if (src != null && type == LumenShaderType.FRAGMENT) {
                return LumenLegacyFragmentShaders.wrapIfLegacySnippet(id, src);
            }
            return src;
        };
        DirectGlCompiledPipeline compiled = DirectGlCompiledPipeline.compile(pipeline, adapted, includeResolver);
        compiledPipelines.put(pipeline, compiled);
        return compiled;
    }

    DirectGlCompiledPipeline resolveCompiledPipeline(LumenRenderPipeline pipeline) {
        return (DirectGlCompiledPipeline) precompilePipeline(pipeline, defaultShaderSource);
    }

    @Override
    public void releasePipeline(LumenRenderPipeline pipeline) {
        DirectGlCompiledPipeline removed = compiledPipelines.remove(pipeline);
        if (removed != null) {
            removed.close();
        }
    }

    @Override
    public void clearPipelineCache() {
        for (DirectGlCompiledPipeline p : compiledPipelines.values()) {
            p.close();
        }
        compiledPipelines.clear();
    }

    @Override
    public void close() {
        clearPipelineCache();
        framebufferCache.clear();
        transientMemory.close();
        if (sharedVao != 0) {
            GL30C.glDeleteVertexArrays(sharedVao);
            sharedVao = 0;
        }
    }
}
