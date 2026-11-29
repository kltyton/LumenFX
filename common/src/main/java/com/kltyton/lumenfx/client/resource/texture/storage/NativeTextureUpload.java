package com.kltyton.lumenfx.client.resource.texture.storage;

import com.kltyton.lumenfx.client.render.compute.ComputeTexture;
import com.kltyton.lumenfx.client.render.texture.layer.TextureLayerViews;
import com.kltyton.lumenfx.client.resource.texture.PreparedTexture;
import com.kltyton.lumenfx.client.resource.texture.TextureStorageFormat;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.nio.ByteBuffer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;
import org.lwjgl.opengl.GL40C;

/** Uploads the original block layout without passing it through RGBA copy contracts. */
public final class NativeTextureUpload {
    private NativeTextureUpload() { }

    public static LumenGpuTexture upload(LumenGpuDevice device, PreparedTexture source) {
        NativeTextureStorage storage = new NativeTextureStorage(
                TextureStorageFormat.from(source.metadata().cookedFormat()), source.metadata().srgb());
        if (device.isOpenGl()) return uploadGl(device, source, storage);
        if (device.isVulkan()) return LumenVulkanBridge.require().uploadNativeTexture(device, source, storage);
        throw new IllegalStateException("Unsupported source texture backend " + device.getClass().getName());
    }

    public static LumenGpuTextureView createView(LumenGpuDevice device, LumenGpuTexture texture) {
        if (device.isVulkan()) {
            return LumenVulkanBridge.require().createNativeTextureView(device, texture);
        }
        return device.createTextureView(texture);
    }

    public static LumenGpuTextureView createRasterArrayView(LumenGpuDevice device, ComputeTexture array) {
        if (device.isVulkan()) {
            return LumenVulkanBridge.require().createNativeRasterArrayView(device, array);
        }
        return TextureLayerViews.createArray(device, array);
    }

    public static ComputeTexture uploadArray(LumenGpuDevice device, PreparedTexture source) {
        if (!source.array()) throw new IllegalArgumentException("A source array layout is required");
        LumenGpuTexture texture = upload(device, source);
        try {
            if (device.isOpenGl()) {
                NativeTextureStorage storage = (NativeTextureStorage) texture.sampledStorageMetadata();
                int glFormat = storage != null ? storage.glFormat() : GL11C.GL_RGBA8;
                return ComputeTexture.sourceArray(texture, 0, texture.glHandle(), GL30C.GL_TEXTURE_2D_ARRAY, glFormat,
                        () -> LumenGpu.queueFencedTask(texture::close));
            }
            return (ComputeTexture) LumenVulkanBridge.require().wrapUploadedNativeArray(device, texture);
        } catch (RuntimeException | Error failure) {
            texture.close();
            throw failure;
        }
    }

    private static LumenGpuTexture uploadGl(LumenGpuDevice device, PreparedTexture source, NativeTextureStorage storage) {
        if (!storage.format().supportedGl(GL.getCapabilities()))
            throw new IllegalStateException("Source texture storage is not supported by this GL device: " + storage.format());
        while (GL11C.glGetError() != GL11C.GL_NO_ERROR) { }
        boolean array = source.array();
        boolean cube = source.cube();
        boolean cubeArray = source.cubeArray();
        boolean layeredUpload = array || cubeArray;
        if (cubeArray && !GL.getCapabilities().OpenGL40)
            throw new IllegalStateException("Source texture requires cubemap array sampling: " + source.id());
        int target = cubeArray ? GL40C.GL_TEXTURE_CUBE_MAP_ARRAY
                : array ? GL30C.GL_TEXTURE_2D_ARRAY : cube ? GL13C.GL_TEXTURE_CUBE_MAP : GL11C.GL_TEXTURE_2D;
        if (layeredUpload && source.layers() > GL11C.glGetInteger(GL30C.GL_MAX_ARRAY_TEXTURE_LAYERS))
            throw new IllegalArgumentException("Source texture array exceeds the GL layer limit: " + source.id());
        if ((cube || cubeArray) && source.metadata().width() > GL11C.glGetInteger(GL13C.GL_MAX_CUBE_MAP_TEXTURE_SIZE))
            throw new IllegalArgumentException("Source cubemap exceeds the GL face limit: " + source.id());
        int binding = GL11C.glGetInteger(cubeArray ? GL40C.GL_TEXTURE_BINDING_CUBE_MAP_ARRAY : array ? GL30C.GL_TEXTURE_BINDING_2D_ARRAY
                : cube ? GL13C.GL_TEXTURE_BINDING_CUBE_MAP : GL11C.GL_TEXTURE_BINDING_2D);
        int alignment = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
        int rowLength = GL11C.glGetInteger(GL12C.GL_UNPACK_ROW_LENGTH);
        int skipRows = GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_ROWS);
        int skipPixels = GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_PIXELS);
        int swapBytes = GL11C.glGetInteger(GL11C.GL_UNPACK_SWAP_BYTES);
        int imageHeight = layeredUpload ? GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT) : 0;
        int skipImages = layeredUpload ? GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES) : 0;
        int id = GL11C.glGenTextures();
        try {
            GL11C.glBindTexture(target, id);
            if (layeredUpload) {
                GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, 0);
                GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, 0);
            }
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, 1);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_ROW_LENGTH, 0);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_ROWS, 0);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_PIXELS, 0);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, 0);
            int levels = source.mips().size();
            GL11C.glTexParameteri(target, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            GL11C.glTexParameteri(target, GL12C.GL_TEXTURE_MAX_LEVEL, levels - 1);
            for (int level = 0; level < levels; level++) {
                int width = Math.max(1, source.metadata().width() >> level);
                int height = Math.max(1, source.metadata().height() >> level);
                ByteBuffer bytes = source.mips().get(level).duplicate();
                if (cube) {
                    int faceBytes = storage.format().byteSize(width, height);
                    for (int face = 0; face < 6; face++) uploadSurface(GL13C.GL_TEXTURE_CUBE_MAP_POSITIVE_X + face,
                            level, storage, width, height, bytes.slice(bytes.position() + face * faceBytes, faceBytes));
                } else if (layeredUpload) {
                    if (storage.format().compressed())
                        GL13C.glCompressedTexImage3D(target, level, storage.glFormat(), width, height, source.layers(), 0, bytes);
                    else GL12C.glTexImage3D(target, level, storage.glFormat(), width, height, source.layers(),
                            0, storage.format().glPixelFormat(), storage.format().glPixelType(), bytes);
                } else uploadSurface(target, level, storage, width, height, bytes);
            }
            int error = GL11C.glGetError();
            if (error != GL11C.GL_NO_ERROR)
                throw new IllegalStateException("Native effect texture upload failed (GL " + error + "): " + source.id());
            int usage = LumenGpuTexture.USAGE_TEXTURE_BINDING | (cube || cubeArray ? LumenGpuTexture.USAGE_CUBEMAP_COMPATIBLE : 0);
            return device.adoptGlTexture(id, target, "LumenFX " + source.id(), usage, null,
                    source.metadata().width(), source.metadata().height(), source.layers(), levels, true, storage);
        } catch (RuntimeException error) {
            LumenGpu.deleteGlTexture(id);
            throw error;
        } finally {
            GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, alignment);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_ROW_LENGTH, rowLength);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_ROWS, skipRows);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_PIXELS, skipPixels);
            GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, swapBytes);
            if (layeredUpload) {
                GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, imageHeight);
                GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, skipImages);
            }
            GL11C.glBindTexture(target, binding);
        }
    }

    private static void uploadSurface(int target, int level, NativeTextureStorage storage, int width, int height, ByteBuffer bytes) {
        if (storage.format().compressed()) GL13C.glCompressedTexImage2D(target, level, storage.glFormat(), width, height, 0, bytes);
        else GL11C.glTexImage2D(target, level, storage.glFormat(), width, height, 0,
                storage.format().glPixelFormat(), storage.format().glPixelType(), bytes);
    }
}
