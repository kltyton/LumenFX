package com.kltyton.lumenfx.client.resource.texture.storage;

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
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;

/** Updates one physical VT pool in the actual source storage, including BC tile payloads. */
public final class NativeTileAtlas implements AutoCloseable {
    private final LumenGpuDevice device;
    private final NativeTextureStorage storage;
    private final LumenGpuTexture image;
    private final LumenGpuTextureView view;

    public NativeTileAtlas(String label, int size, NativeTextureStorage storage, boolean linear) {
        device = LumenGpu.getDevice();
        this.storage = storage;
        if (device.isOpenGl()) {
            image = createGl(device, label, size, storage);
        } else if (device.isVulkan()) {
            image = LumenVulkanBridge.require().createNativeTileAtlas(device, label, size, storage, linear);
        } else {
            throw new IllegalStateException("Unsupported virtual texture device " + device.getClass());
        }
        try {
            view = NativeTextureUpload.createView(device, image);
        } catch (RuntimeException | Error failure) {
            image.close();
            throw failure;
        }
    }

    public LumenGpuTextureView view() { return view; }

    public void write(int x, int y, int size, ByteBuffer pixels) {
        LumenGpu.assertOnRenderThread();
        if (x < 0 || y < 0 || size <= 0 || x > image.getWidth(0) - size || y > image.getHeight(0) - size
                || pixels.remaining() != storage.format().byteSize(size, size)
                || storage.format().compressed() && ((x | y | size) & 3) != 0)
            throw new IllegalArgumentException("Physical virtual texture tile does not fit the atlas");
        int glHandle = image.glHandle();
        if (glHandle != 0) {
            try (var state = new GlUploadState(glHandle)) {
                while (GL11C.glGetError() != GL11C.GL_NO_ERROR) { }
                if (storage.format().compressed())
                    GL13C.glCompressedTexSubImage2D(GL11C.GL_TEXTURE_2D, 0, x, y, size, size, storage.glFormat(), pixels);
                else GL11C.glTexSubImage2D(GL11C.GL_TEXTURE_2D, 0, x, y, size, size,
                        storage.format().glPixelFormat(), storage.format().glPixelType(), pixels);
                requireGlSuccess("upload");
            }
        } else {
            LumenVulkanBridge.require().writeNativeTile(device, image, x, y, size, pixels);
        }
    }

    @Override public void close() {
        LumenGpu.queueFencedTask(() -> {
            try { view.close(); } finally { image.close(); }
        });
    }

    private static LumenGpuTexture createGl(LumenGpuDevice device, String label, int size, NativeTextureStorage storage) {
        if (!storage.format().supportedGl(GL.getCapabilities()))
            throw new IllegalStateException("Virtual texture format is unavailable on this GL device: " + storage.format());
        int id = GL11C.glGenTextures();
        try (var state = new GlUploadState(id)) {
            while (GL11C.glGetError() != GL11C.GL_NO_ERROR) { }
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, 0);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, storage.glFormat(), size, size, 0,
                    storage.format().compressed() ? GL11C.GL_RGBA : storage.format().glPixelFormat(),
                    storage.format().compressed() ? GL11C.GL_UNSIGNED_BYTE : storage.format().glPixelType(), 0L);
            requireGlSuccess("allocation");
            return device.adoptGlTexture(id, GL11C.GL_TEXTURE_2D, label, LumenGpuTexture.USAGE_TEXTURE_BINDING,
                    null, size, size, 1, 1, true, storage);
        } catch (RuntimeException | Error failure) {
            LumenGpu.deleteGlTexture(id);
            throw failure;
        }
    }

    private static void requireGlSuccess(String operation) {
        int error = GL11C.glGetError();
        if (error != GL11C.GL_NO_ERROR) throw new IllegalStateException("GL virtual texture " + operation + " failed: " + error);
    }

    private static final class GlUploadState implements AutoCloseable {
        private static final int[] PARAMETERS = {
                GL11C.GL_UNPACK_ALIGNMENT, GL12C.GL_UNPACK_ROW_LENGTH, GL12C.GL_UNPACK_SKIP_ROWS,
                GL12C.GL_UNPACK_SKIP_PIXELS, GL11C.GL_UNPACK_SWAP_BYTES
        };
        private final int binding = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        private final int unpackBuffer = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
        private final int[] unpack = new int[PARAMETERS.length];

        GlUploadState(int texture) {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, 0);
            for (int index = 0; index < PARAMETERS.length; index++) {
                unpack[index] = GL11C.glGetInteger(PARAMETERS[index]);
                GL11C.glPixelStorei(PARAMETERS[index], index == 0 ? 1 : 0);
            }
        }

        @Override public void close() {
            for (int index = 0; index < PARAMETERS.length; index++) GL11C.glPixelStorei(PARAMETERS[index], unpack[index]);
            GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, unpackBuffer);
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, binding);
        }
    }
}
