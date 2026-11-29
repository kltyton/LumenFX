package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenScissorState;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBufferSlice;
import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.systems.RenderPass;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.systems.ScissorState;
import net.minecraft.client.Minecraft;
import org.joml.Matrix4f;
import org.joml.Matrix4fc;
import org.joml.Vector3f;
import org.joml.Vector3fc;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;

/** Installs MC 26.2 Blaze3D / MC 26.3 RenderPearl as the active {@link LumenGpu} backend. */
public final class Blaze3dLumenGpuBackend implements LumenGpu.Backend {
    public static final Blaze3dLumenGpuBackend INSTANCE = new Blaze3dLumenGpuBackend();

    private volatile @Nullable GpuDevice lastNativeDevice;
    private volatile @Nullable Blaze3dGpuDevice cachedDevice;

    private Blaze3dLumenGpuBackend() { }

    public static void ensureInstalled() {
        if (!LumenGpu.isInstalled()) {
            LumenGpu.install(INSTANCE);
        }
        if (com.kltyton.lumenfx.gpu.LumenVulkanBridge.get() == null) {
            com.kltyton.lumenfx.gpu.LumenVulkanBridge.install(Blaze3dVulkanBridge.INSTANCE);
        }
    }

    @Override public void assertOnRenderThread() { RenderSystem.assertOnRenderThread(); }
    @Override public boolean isOnRenderThread() { return RenderSystem.isOnRenderThread(); }

    @Override
    public LumenGpuDevice getDevice() {
        GpuDevice nativeDevice = RenderSystem.getDevice();
        if (nativeDevice == lastNativeDevice && cachedDevice != null) {
            return cachedDevice;
        }
        Blaze3dGpuDevice wrapped = new Blaze3dGpuDevice(nativeDevice);
        lastNativeDevice = nativeDevice;
        cachedDevice = wrapped;
        return wrapped;
    }

    @Override public void queueFencedTask(Runnable task) { RenderSystem.queueFencedTask(task); }

    @Override
    public @Nullable LumenGpuBufferSlice getShaderFog() {
        return Blaze3dConversions.fromNative(RenderSystem.getShaderFog());
    }

    @Override
    public void setShaderFog(@Nullable LumenGpuBufferSlice fog) {
        RenderSystem.setShaderFog(fog == null ? null : Blaze3dConversions.toNative(fog));
    }

    @Override
    public LumenShaderSource defaultShaderSource() {
        return (id, type) -> Minecraft.getInstance().getShaderManager().getShader(
                id, Blaze3dConversions.toNative(type));
    }

    @Override
    public LumenRenderTarget mainRenderTarget() {
        return new Blaze3dRenderTarget(Minecraft.getInstance().gameRenderer.mainRenderTarget());
    }

    @Override
    public @Nullable LumenGpuTextureView outputColorTextureOverride() {
        var view = Blaze3dPipelineCacheOps.outputColorOverride();
        return view == null ? null : new Blaze3dGpuTextureView(view);
    }

    @Override
    public @Nullable LumenGpuTextureView outputDepthTextureOverride() {
        var view = Blaze3dPipelineCacheOps.outputDepthOverride();
        return view == null ? null : new Blaze3dGpuTextureView(view);
    }

    @Override
    public @Nullable LumenGpuBufferSlice getProjectionMatrixBuffer() {
        return Blaze3dConversions.fromNative(RenderSystem.getProjectionMatrixBuffer());
    }

    @Override
    public LumenProjectionType getProjectionType() {
        return Blaze3dConversions.fromNative(RenderSystem.getProjectionType());
    }

    @Override
    public void setProjectionMatrix(LumenGpuBufferSlice buffer, LumenProjectionType type) {
        RenderSystem.setProjectionMatrix(Blaze3dConversions.toNative(buffer), Blaze3dConversions.toNative(type));
    }

    @Override
    public @Nullable LumenGpuBufferSlice getGlobalSettingsUniform() {
        var buf = RenderSystem.getGlobalSettingsUniform();
        return buf == null ? null : new Blaze3dGpuBuffer(buf).slice();
    }

    @Override
    public void setGlobalSettingsUniform(@Nullable LumenGpuBufferSlice globals) {
        RenderSystem.setGlobalSettingsUniform(globals == null ? null : Blaze3dConversions.toNative(globals.buffer()));
    }

    @Override
    public void bindDefaultUniforms(LumenRenderPass pass) {
        RenderSystem.bindDefaultUniforms((RenderPass) pass.nativeHandle());
    }

    @Override
    public LumenGpuBufferSlice writeDynamicTransform(Matrix4fc modelView, Vector4fc colorModulator,
                                                     Vector3fc modelOffset, Matrix4fc textureMatrix) {
        return Blaze3dConversions.fromNative(RenderSystem.getDynamicUniforms().writeTransform(
                new Matrix4f(modelView), new Vector4f(colorModulator),
                new Vector3f(modelOffset), new Matrix4f(textureMatrix)));
    }

    @Override
    public Matrix4f getModelViewMatrixCopy() {
        return RenderSystem.getModelViewMatrixCopy();
    }

    @Override
    public LumenScissorState getScissorStateForRenderTypeDraws() {
        ScissorState nativeScissor = RenderSystem.getScissorStateForRenderTypeDraws();
        LumenScissorState out = new LumenScissorState();
        if (nativeScissor.enabled()) {
            out.enable(nativeScissor.x(), nativeScissor.y(), nativeScissor.width(), nativeScissor.height());
        }
        return out;
    }

    @Override
    public void deleteGlTexture(int glTextureId) {
        GlStateManager._deleteTexture(glTextureId);
    }

    @Override
    public @Nullable LumenRenderTarget wrapMcRenderTarget(@Nullable Object mcRenderTarget) {
        if (mcRenderTarget == null) return null;
        if (mcRenderTarget instanceof LumenRenderTarget rt) return rt;
        return new Blaze3dRenderTarget((com.mojang.blaze3d.pipeline.RenderTarget) mcRenderTarget);
    }

    @Override
    public com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView mcTextureView(Object mcAbstractTexture) {
        if (mcAbstractTexture instanceof com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView v) return v;
        if (mcAbstractTexture instanceof com.mojang.blaze3d.textures.GpuTextureView v) return new Blaze3dGpuTextureView(v);
        return new Blaze3dGpuTextureView(((net.minecraft.client.renderer.texture.AbstractTexture) mcAbstractTexture).getTextureView());
    }

    @Override
    public com.kltyton.lumenfx.gpu.texture.LumenGpuSampler mcTextureSampler(Object mcAbstractTexture) {
        if (mcAbstractTexture instanceof com.kltyton.lumenfx.gpu.texture.LumenGpuSampler s) return s;
        if (mcAbstractTexture instanceof com.mojang.blaze3d.textures.GpuSampler s) return new Blaze3dGpuSampler(s);
        return new Blaze3dGpuSampler(((net.minecraft.client.renderer.texture.AbstractTexture) mcAbstractTexture).getSampler());
    }

    @Override
    public com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView wrapNativeTextureView(Object nativeView) {
        if (nativeView instanceof com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView v) return v;
        return new Blaze3dGpuTextureView((com.mojang.blaze3d.textures.GpuTextureView) nativeView);
    }
}
