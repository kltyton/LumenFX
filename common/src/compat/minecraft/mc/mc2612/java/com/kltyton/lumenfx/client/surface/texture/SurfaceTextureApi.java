package com.kltyton.lumenfx.client.surface.texture;

import com.kltyton.lumenfx.client.surface.compositor.SurfaceOutputTexture;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceAlbedoTexture;
import com.mojang.blaze3d.opengl.GlTexture;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import com.mojang.blaze3d.textures.TextureFormat;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;

/** Minecraft 26.1.2 GPU-texture API adapter for runtime surface maps. */
public final class SurfaceTextureApi {
    private SurfaceTextureApi() { }

    public static AbstractTexture createAndRegister(TextureManager manager, Identifier id, String label,
            int width, int height, byte[] rgba) {
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        DynamicTexture texture = null;
        try {
            write(image, width, height, rgba);
            texture = new DynamicTexture(() -> label, image);
            manager.register(id, texture);
            return texture;
        } catch (RuntimeException | Error failure) {
            if (texture == null) image.close(); else texture.close();
            throw failure;
        }
    }

    public static void close(AbstractTexture texture) {
        texture.close();
    }

    public static SurfaceOutputTexture createSurfaceOutput(String label, int width, int height, int mipLevels,
            boolean crispPixelAlbedo) {
        int usage = GpuTexture.USAGE_TEXTURE_BINDING | GpuTexture.USAGE_RENDER_ATTACHMENT
                | GpuTexture.USAGE_COPY_DST | GpuTexture.USAGE_COPY_SRC;
        GpuTexture texture = RenderSystem.getDevice().createTexture(label, usage, TextureFormat.RGBA8,
                width, height, 1, crispPixelAlbedo ? 1 : mipLevels);
        GpuTextureView view = RenderSystem.getDevice().createTextureView(texture);
        return new GpuSurfaceOutputTexture(texture, view);
    }

    public static void attachSurfaceTextures(DynamicSurfaceAlbedoTexture albedo,
            SurfaceOutputTexture color, SurfaceOutputTexture normal, SurfaceOutputTexture specular,
            boolean crispPixelAlbedo) {
        GpuSurfaceOutputTexture a = (GpuSurfaceOutputTexture) color;
        GpuSurfaceOutputTexture n = (GpuSurfaceOutputTexture) normal;
        GpuSurfaceOutputTexture s = (GpuSurfaceOutputTexture) specular;
        albedo.attach(a.texture, a.view, n.texture, n.view, s.texture, s.view, crispPixelAlbedo);
    }

    private static final class GpuSurfaceOutputTexture implements SurfaceOutputTexture {
        private final GpuTexture texture;
        private final GpuTextureView view;
        private GpuSurfaceOutputTexture(GpuTexture texture, GpuTextureView view) {
            this.texture = texture;
            this.view = view;
        }
        @Override public int glId() {
            if (texture instanceof GlTexture gl && !gl.isClosed()) return gl.glId();
            return 0;
        }
        @Override public boolean isClosed() { return texture.isClosed(); }
        @Override public void close() { view.close(); texture.close(); }
    }

    private static void write(NativeImage image, int width, int height, byte[] rgba) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int offset = (y * width + x) * 4;
                int argb = ((rgba[offset + 3] & 255) << 24) | ((rgba[offset] & 255) << 16)
                        | ((rgba[offset + 1] & 255) << 8) | (rgba[offset + 2] & 255);
                image.setPixel(x, y, argb);
            }
        }
    }
}
