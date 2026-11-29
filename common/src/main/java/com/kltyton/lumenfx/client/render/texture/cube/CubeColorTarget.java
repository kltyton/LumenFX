package com.kltyton.lumenfx.client.render.texture.cube;

import com.kltyton.lumenfx.client.render.compute.ComputeUsage;
import com.kltyton.lumenfx.client.render.compute.format.ComputeColorViews;
import com.kltyton.lumenfx.client.render.math.SourceColorMath;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Optional;
import org.joml.Vector4f;
import org.joml.Vector4fc;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL43C;

/** A color cubemap with a full sampled view and explicit per-face initialization. */
public final class CubeColorTarget implements AutoCloseable {
    private final LumenGpuTexture texture;
    private final LumenGpuTextureView sampled;
    private final @Nullable LumenGpuDevice vulkanDevice;
    private final int glStorage;
    private final long vkStorage;
    private boolean closed;

    public static int maximumSize() {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.getDevice();
        int maximum = device.getDeviceInfo().limits().maxTextureSize();
        if (device.isOpenGl()) {
            return Math.min(maximum, GL11C.glGetInteger(GL13C.GL_MAX_CUBE_MAP_TEXTURE_SIZE));
        }
        if (device.isVulkan()) {
            return Math.min(maximum, LumenVulkanBridge.require().maxCubeTextureSize(device));
        }
        throw new IllegalStateException("Unsupported cube texture backend");
    }

    public CubeColorTarget(String label, LumenGpuFormat format, int size, Vector4fc clear) {
        this(label, format, size, 1, false, false, clear);
    }

    public CubeColorTarget(String label, LumenGpuFormat format, int size, int mips, boolean writable, boolean srgb, Vector4fc clear) {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.getDevice();
        vulkanDevice = device.isVulkan() ? device : null;
        if (srgb && format != LumenGpuFormat.RGBA8_UNORM) throw new IllegalArgumentException("sRGB cube views require RGBA8_UNORM");
        if (device.isOpenGl()) {
            texture = GlCubeRenderTexture.create(device, label, format, size, mips, writable);
        } else {
            int usage = LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING | LumenGpuTexture.USAGE_CUBEMAP_COMPATIBLE
                    | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST | (writable ? ComputeUsage.STORAGE_IMAGE : 0);
            texture = srgb ? ComputeColorViews.withSrgbAllocation(() -> device.createTexture(label, usage, format, size, size, 6, mips))
                    : device.createTexture(label, usage, format, size, size, 6, mips);
        }
        LumenGpuTextureView view = null;
        int glAlias = 0;
        long vkAlias = 0;
        try {
            view = srgb ? ComputeColorViews.cubeView(texture, mips) : device.createTextureView(texture);
            if (writable) {
                if (vulkanDevice != null) {
                    vkAlias = LumenVulkanBridge.require().createCubeStorageView(vulkanDevice, texture, format);
                } else if (device.isOpenGl()) {
                    glAlias = createGlStorage(texture, format);
                } else {
                    throw new IllegalStateException("Cube storage has no device implementation");
                }
            }
            var encoder = device.createCommandEncoder();
            var color = new Vector4f(clear);
            if (srgb) color.set(SourceColorMath.srgb8(clear.x()) / 255f, SourceColorMath.srgb8(clear.y()) / 255f,
                    SourceColorMath.srgb8(clear.z()) / 255f, clear.w());
            for (int mip = 0; mip < mips; mip++) {
                int extent = Math.max(1, size >> mip);
                for (int layer = 0; layer < 6; layer++) try (var face = CubeFaceViews.create(device, texture, layer, mip);
                        var pass = encoder.createRenderPass(LumenRenderPassDescriptor.create(() -> label)
                                .withColorAttachment(face, Optional.of(color))
                                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, extent, extent)))) { }
            }
        } catch (RuntimeException | Error failure) {
            try { releaseStorage(glAlias, vkAlias); }
            finally {
                try { if (view != null) view.close(); }
                finally { texture.close(); }
            }
            throw failure;
        }
        sampled = view;
        glStorage = glAlias;
        vkStorage = vkAlias;
    }

    public LumenGpuTextureView view() { return sampled; }
    public LumenGpuTexture texture() { return texture; }
    public boolean writable() { return !closed && (glStorage != 0 || vkStorage != 0); }
    public LumenGpuFormat format() { return texture.getFormat(); }
    public int glStorageTexture() {
        if (closed || glStorage == 0) throw new IllegalStateException("Cube storage GL array view is unavailable");
        return glStorage;
    }
    public int glStorageFormat() { return format().glInternalFormat(); }
    public long vkStorageView() {
        if (closed || vkStorage == 0) throw new IllegalStateException("Cube storage Vulkan array view is unavailable");
        return vkStorage;
    }

    private static int createGlStorage(LumenGpuTexture texture, LumenGpuFormat format) {
        int internal = format.glInternalFormat();
        if (GL43C.glGetInternalformati(GL30C.GL_TEXTURE_2D_ARRAY, internal, GL43C.GL_SHADER_IMAGE_STORE) == 0)
            throw new IllegalArgumentException("Cube format does not support array image stores: " + format);
        int alias = GL11C.glGenTextures();
        while (GL11C.glGetError() != GL11C.GL_NO_ERROR) { }
        try {
            GL43C.glTextureView(alias, GL30C.GL_TEXTURE_2D_ARRAY, texture.glHandle(), internal, 0, 1, 0, 6);
            int error = GL11C.glGetError();
            if (error != GL11C.GL_NO_ERROR) throw new IllegalStateException("Cube storage view failed with GL error " + error);
            return alias;
        } catch (RuntimeException | Error failure) {
            LumenGpu.deleteGlTexture(alias);
            throw failure;
        }
    }

    private void releaseStorage(int gl, long vk) {
        if (gl != 0) LumenGpu.queueFencedTask(() -> LumenGpu.deleteGlTexture(gl));
        var device = vulkanDevice;
        if (vk != 0 && device != null) {
            LumenVulkanBridge.require().destroyImageView(device, vk);
        }
    }

    @Override public void close() {
        if (closed) return;
        closed = true;
        try { releaseStorage(glStorage, vkStorage); }
        finally {
            try { sampled.close(); }
            finally { texture.close(); }
        }
    }
}
