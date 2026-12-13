package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.client.render.compute.VolumeGpuTexture;
import com.kltyton.lumenfx.client.render.compute.format.ComputeColorViews;
import com.kltyton.lumenfx.client.resource.texture.TextureStorageFormat;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureCreation;
import com.kltyton.lumenfx.client.resource.texture.storage.NativeTextureStorage;
import com.kltyton.lumenfx.client.resource.texture.storage.SampledTextureStorage;
import com.kltyton.lumenfx.gpu.LumenCommandEncoder;
import com.kltyton.lumenfx.gpu.LumenDeviceInfo;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.buffer.LumenGpuBuffer;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompiledPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import com.kltyton.lumenfx.gpu.pipeline.LumenShaderSource;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import com.kltyton.lumenfx.gpu.texture.LumenRenderTarget;
import com.mojang.blaze3d.GpuFormat;
import com.mojang.blaze3d.opengl.FrameBufferCache;
import com.mojang.blaze3d.opengl.GlDevice;
import com.mojang.blaze3d.opengl.GlStateManager;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.opengl.GlTextureView;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.systems.DeviceFeatures;
import com.mojang.blaze3d.systems.DeviceInfo;
import com.mojang.blaze3d.systems.DeviceLimits;
import com.mojang.blaze3d.systems.GpuDevice;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.vulkan.VulkanDevice;
import com.mojang.blaze3d.vulkan.VulkanGpuTexture;
import com.mojang.blaze3d.vulkan.VulkanGpuTextureView;
import java.nio.ByteBuffer;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.opengl.GL40C;
import org.lwjgl.opengl.GL43C;
import org.lwjgl.vulkan.VK12;

/** Thin zero-overhead {@link LumenGpuDevice} backed by MC 26.2 Blaze3D / MC 26.3 RenderPearl. */
public final class Blaze3dGpuDevice implements LumenGpuDevice {
    /** Marker interface for sRGB-aliased Blaze3D texture views (GL and Vulkan). */
    interface SrgbViewMarker { }

    private final GpuDevice device;
    private volatile @Nullable LumenDeviceInfo cachedInfo;

    public Blaze3dGpuDevice(GpuDevice device) {
        this.device = device;
    }

    public GpuDevice unwrap() { return device; }

    @Override public boolean isOpenGl() { return device.backend instanceof GlDevice; }
    @Override public boolean isVulkan() { return device.backend instanceof VulkanDevice; }

    @Override
    public LumenDeviceInfo getDeviceInfo() {
        LumenDeviceInfo info = cachedInfo;
        if (info != null) return info;
        DeviceInfo nativeInfo = device.getDeviceInfo();
        DeviceLimits l = nativeInfo.limits();
        DeviceFeatures f = nativeInfo.features();
        info = new LumenDeviceInfo(
                nativeInfo.name(),
                nativeInfo.vendorName(),
                nativeInfo.driverInfo(),
                nativeInfo.isZZeroToOne(),
                nativeInfo.backendName(),
                nativeInfo.timestampPeriod(),
                new LumenDeviceInfo.Limits(
                        l.maxAnisotropy(), l.minUniformOffsetAlignment(), l.maxTextureSize(),
                        l.maxMemoryAllocationSize(), l.maxMultiDrawDirectInterleavedDrawCount(),
                        l.maxColorAttachments()
                ),
                new LumenDeviceInfo.Features(
                        f.shaderDrawParameters(), f.multiDrawDirectInterleaved(),
                        f.multiDrawDirectSeparate(), f.multiDrawIndirect(),
                        f.drawIndirect(), f.nonZeroFirstInstance(), f.persistentMapping()
                ),
                nativeInfo.underlyingExtensions()
        );
        cachedInfo = info;
        return info;
    }

    @Override
    public LumenCommandEncoder createCommandEncoder() {
        return new Blaze3dCommandEncoder(device.createCommandEncoder(), isVulkan());
    }

    @Override
    public LumenGpuSampler createSampler(LumenAddressMode addressU, LumenAddressMode addressV,
                                         LumenFilterMode minFilter, LumenFilterMode magFilter,
                                         int maxAnisotropy, OptionalDouble maxLod) {
        return new Blaze3dGpuSampler(device.createSampler(
                Blaze3dConversions.toNative(addressU),
                Blaze3dConversions.toNative(addressV),
                Blaze3dConversions.toNative(minFilter),
                Blaze3dConversions.toNative(magFilter),
                maxAnisotropy,
                maxLod
        ));
    }

    @Override
    public LumenGpuTexture createTexture(@Nullable Supplier<String> label, int usage, LumenGpuFormat format,
                                         int width, int height, int depthOrLayers, int mipLevels) {
        return new Blaze3dGpuTexture(device.createTexture(
                label, usage, Blaze3dConversions.toNative(format), width, height, depthOrLayers, mipLevels));
    }

    @Override
    public LumenGpuTexture adoptGlTexture(int glId, int glTarget, @Nullable String label, int usage,
                                          @Nullable LumenGpuFormat format, int width, int height,
                                          int depthOrLayers, int mipLevels, boolean owned,
                                          @Nullable Object storageMetadata) {
        if (!(device.backend instanceof GlDevice gl)) {
            throw new UnsupportedOperationException("adoptGlTexture requires OpenGL backend");
        }
        String resolvedLabel = label == null ? "lumenfx_gl_texture" : label;
        GpuFormat nativeFmt = format == null ? GpuFormat.RGBA8_UNORM : Blaze3dConversions.toNative(format);
        GlTexture adopted;
        if (storageMetadata instanceof NativeTextureStorage storage) {
            adopted = new AdoptedSourceGlTexture(
                    usage, resolvedLabel, width, height, depthOrLayers, mipLevels,
                    glId, gl.frameBufferCache(), owned, storage, glTarget == GL40C.GL_TEXTURE_CUBE_MAP_ARRAY);
        } else if (glTarget == GL12C.GL_TEXTURE_3D) {
            adopted = new AdoptedGlVolumeTexture(
                    usage, resolvedLabel, nativeFmt, width, height, depthOrLayers, mipLevels,
                    glId, gl.frameBufferCache(), owned);
        } else {
            adopted = new AdoptedGlTexture(
                    usage, resolvedLabel, nativeFmt, width, height, depthOrLayers, mipLevels,
                    glId, gl.frameBufferCache(), owned);
        }
        return new Blaze3dGpuTexture(adopted);
    }

    private static class AdoptedGlTexture extends GlTexture {
        private final boolean owned;

        AdoptedGlTexture(int usage, String label, GpuFormat format,
                         int width, int height, int depthOrLayers, int mipLevels,
                         int id, FrameBufferCache cache, boolean owned) {
            super(usage, label, format, width, height, depthOrLayers, mipLevels, id, cache);
            this.owned = owned;
        }

        @Override
        public void close() {
            if (owned) {
                super.close();
            }
        }
    }

    private static final class AdoptedGlVolumeTexture extends AdoptedGlTexture implements VolumeGpuTexture {
        AdoptedGlVolumeTexture(int usage, String label, GpuFormat format,
                               int width, int height, int depth, int mipLevels,
                               int id, FrameBufferCache cache, boolean owned) {
            super(usage, label, format, width, height, depth, mipLevels, id, cache, owned);
        }
    }

    private static final class AdoptedSourceGlTexture extends AdoptedGlTexture implements SampledTextureStorage {
        private final NativeTextureStorage storage;
        private final boolean cubeArray;

        AdoptedSourceGlTexture(int usage, String label, int width, int height, int layers, int mipLevels,
                               int id, FrameBufferCache cache, boolean owned,
                               NativeTextureStorage storage, boolean cubeArray) {
            super(usage, label, GpuFormat.RGBA8_UNORM, width, height, layers, mipLevels, id, cache, owned);
            this.storage = storage;
            this.cubeArray = cubeArray;
        }

        @Override public int getWidth(int level) { return Math.max(1, super.getWidth(level)); }
        @Override public int getHeight(int level) { return Math.max(1, super.getHeight(level)); }
        @Override public NativeTextureStorage sampledStorage() { return storage; }
        @Override public boolean cubeArray() { return cubeArray; }

        @Override
        public GpuFormat getFormat() {
            throw new UnsupportedOperationException("Sample-only source storage has no host GpuFormat: " + storage);
        }
    }

    @Override
    public LumenGpuTextureView createTextureView(LumenGpuTexture texture) {
        return new Blaze3dGpuTextureView(device.createTextureView(Blaze3dConversions.toNative(texture)));
    }

    @Override
    public LumenGpuTextureView createTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels) {
        return new Blaze3dGpuTextureView(device.createTextureView(
                Blaze3dConversions.toNative(texture), baseMipLevel, mipLevels));
    }

    @Override
    public LumenGpuTextureView createSrgbTextureView(LumenGpuTexture texture, int baseMipLevel, int mipLevels, boolean cube) {
        GpuTexture nativeTexture = Blaze3dConversions.toNative(texture);
        if (device.backend instanceof GlDevice gl) {
            return new Blaze3dGpuTextureView(new GlSrgbView(gl, (GlTexture) nativeTexture, baseMipLevel, mipLevels, cube));
        }
        if (device.backend instanceof VulkanDevice vk) {
            VulkanGpuTexture vkTex = (VulkanGpuTexture) nativeTexture;
            int usage = VK12.VK_IMAGE_USAGE_SAMPLED_BIT;
            if ((vkTex.usage() & GpuTexture.USAGE_RENDER_ATTACHMENT) != 0) {
                usage |= VK12.VK_IMAGE_USAGE_COLOR_ATTACHMENT_BIT;
            }
            return new Blaze3dGpuTextureView(ComputeColorViews.withSrgbViewUsage(usage, () ->
                    NativeTextureCreation.colorTarget(new NativeTextureStorage(TextureStorageFormat.RGBA8, true),
                            () -> new VulkanSrgbView(vk, vkTex, baseMipLevel, mipLevels))));
        }
        throw new IllegalStateException("Unsupported storage color view backend");
    }

    private static final class VulkanSrgbView extends VulkanGpuTextureView implements SrgbViewMarker {
        VulkanSrgbView(VulkanDevice device, VulkanGpuTexture texture, int baseMip, int mips) {
            super(device, texture, baseMip, mips);
        }
    }

    private static final class GlSrgbView extends GlTextureView implements SrgbViewMarker {
        private int id;

        GlSrgbView(GlDevice device, GlTexture texture, int baseMip, int mips, boolean cube) {
            super(texture, baseMip, mips, device.frameBufferCache());
            id = GlStateManager._genTexture();
            try {
                GlStateManager.clearGlErrors();
                GL43C.glTextureView(id, cube ? GL13C.GL_TEXTURE_CUBE_MAP : GL11C.GL_TEXTURE_2D,
                        texture.glId(), GL21C.GL_SRGB8_ALPHA8, baseMip, mips, 0, cube ? 6 : 1);
                int error = GlStateManager._getError();
                if (error != GL11C.GL_NO_ERROR) {
                    throw new IllegalStateException("sRGB storage view creation failed: " + error);
                }
            } catch (RuntimeException | Error error) {
                GlStateManager._deleteTexture(id);
                id = 0;
                super.close();
                throw error;
            }
        }

        @Override public int glId() { return id; }
        @Override public int fboMipLevel() { return 0; }

        @Override
        public void close() {
            if (isClosed()) return;
            super.close();
            int released = id;
            id = 0;
            if (released != 0) {
                LumenGpu.queueFencedTask(() -> GlStateManager._deleteTexture(released));
            }
        }
    }

    @Override
    public LumenGpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, long size) {
        return new Blaze3dGpuBuffer(device.createBuffer(label, usage, size), true);
    }

    @Override
    public LumenGpuBuffer createBuffer(@Nullable Supplier<String> label, int usage, ByteBuffer initialData) {
        return new Blaze3dGpuBuffer(device.createBuffer(label, usage, initialData), true);
    }

    @Override
    public LumenRenderTarget createTextureTarget(@Nullable String label, int width, int height,
                                                 boolean useDepth, LumenGpuFormat colorFormat) {
        return new Blaze3dRenderTarget(new TextureTarget(
                label, width, height, useDepth, Blaze3dConversions.toNative(colorFormat)));
    }

    @Override
    public LumenCompiledPipeline precompilePipeline(LumenRenderPipeline pipeline) {
        var compiled = device.precompilePipeline(Blaze3dConversions.toNative(pipeline));
        Blaze3dPipelineCacheOps.realizeCompiledOpenGlProgram(compiled);
        return () -> compiled != null && compiled.isValid();
    }

    @Override
    public LumenCompiledPipeline precompilePipeline(LumenRenderPipeline pipeline, LumenShaderSource shaderSource) {
        var compiled = device.precompilePipeline(
                Blaze3dConversions.toNative(pipeline), Blaze3dConversions.toNative(shaderSource));
        Blaze3dPipelineCacheOps.realizeCompiledOpenGlProgram(compiled);
        return () -> compiled != null && compiled.isValid();
    }

    @Override
    public void releasePipeline(LumenRenderPipeline pipeline) {
        RenderPipeline nativePipeline = Blaze3dConversions.peekNativePipeline(pipeline);
        Blaze3dConversions.forgetPipeline(pipeline);
        if (nativePipeline == null) return;
        Blaze3dPipelineCacheOps.release(device, nativePipeline);
    }

    @Override
    public void clearPipelineCache() {
        Blaze3dPipelineCacheOps.clearAll(device);
    }

    @Override
    public java.util.List<LumenRenderPipeline> standardWorldPipelines() {
        RenderPipeline[] hostPipelines = {
                net.minecraft.client.renderer.RenderPipelines.SOLID_TERRAIN,
                net.minecraft.client.renderer.RenderPipelines.CUTOUT_TERRAIN,
                net.minecraft.client.renderer.RenderPipelines.TRANSLUCENT_TERRAIN,
                net.minecraft.client.renderer.RenderPipelines.SOLID_BLOCK,
                net.minecraft.client.renderer.RenderPipelines.CUTOUT_BLOCK,
                net.minecraft.client.renderer.RenderPipelines.TRANSLUCENT_BLOCK,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_SOLID,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_SOLID_Z_OFFSET_FORWARD,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_CUTOUT,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_CUTOUT_CULL,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_CUTOUT_Z_OFFSET,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_TRANSLUCENT,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_TRANSLUCENT_EMISSIVE,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_TRANSLUCENT_CULL,
                net.minecraft.client.renderer.RenderPipelines.ENTITY_SHADOW,
                net.minecraft.client.renderer.RenderPipelines.ARMOR_CUTOUT_NO_CULL,
                net.minecraft.client.renderer.RenderPipelines.ARMOR_DECAL_CUTOUT_NO_CULL,
                net.minecraft.client.renderer.RenderPipelines.ARMOR_TRANSLUCENT,
                net.minecraft.client.renderer.RenderPipelines.ITEM_CUTOUT,
                net.minecraft.client.renderer.RenderPipelines.ITEM_TRANSLUCENT,
                net.minecraft.client.renderer.RenderPipelines.EYES,
                net.minecraft.client.renderer.RenderPipelines.GLINT,
                net.minecraft.client.renderer.RenderPipelines.SKY,
                net.minecraft.client.renderer.RenderPipelines.SUNRISE_SUNSET,
                net.minecraft.client.renderer.RenderPipelines.STARS,
                net.minecraft.client.renderer.RenderPipelines.CELESTIAL,
                net.minecraft.client.renderer.RenderPipelines.CLOUDS,
                net.minecraft.client.renderer.RenderPipelines.FLAT_CLOUDS,
                net.minecraft.client.renderer.RenderPipelines.OPAQUE_PARTICLE,
                net.minecraft.client.renderer.RenderPipelines.TRANSLUCENT_PARTICLE,
                net.minecraft.client.renderer.RenderPipelines.LINES,
                net.minecraft.client.renderer.RenderPipelines.LINES_TRANSLUCENT,
                net.minecraft.client.renderer.RenderPipelines.LINES_DEPTH_BIAS,
                net.minecraft.client.renderer.RenderPipelines.WATER_MASK,
                net.minecraft.client.renderer.RenderPipelines.WORLD_BORDER,
                net.minecraft.client.renderer.RenderPipelines.WEATHER_DEPTH_WRITE,
                net.minecraft.client.renderer.RenderPipelines.WEATHER_NO_DEPTH_WRITE
        };
        var out = new java.util.ArrayList<LumenRenderPipeline>(hostPipelines.length);
        for (var nativePipeline : hostPipelines) {
            if (nativePipeline != null) {
                out.add(Blaze3dConversions.fromNative(nativePipeline));
            }
        }
        return out;
    }

    @Override public Object nativeHandle() { return device; }
}
