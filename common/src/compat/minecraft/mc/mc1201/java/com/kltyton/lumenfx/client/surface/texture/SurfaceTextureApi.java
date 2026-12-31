package com.kltyton.lumenfx.client.surface.texture;

import com.kltyton.lumenfx.gpu.gl.GlPixelUnpack;
import com.kltyton.lumenfx.client.surface.compositor.SurfaceOutputTexture;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceAlbedoTexture;
import com.mojang.blaze3d.platform.NativeImage;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.client.renderer.texture.TextureManager;
import net.minecraft.resources.Identifier;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL30C;
import java.nio.ByteBuffer;

/** Minecraft 1.20.1 image upload and texture-manager operations for runtime surface maps. */
public final class SurfaceTextureApi {

    public static AbstractTexture createAndRegister(TextureManager manager, Identifier id, String label,
            int width, int height, byte[] rgba) {
        NativeImage image = new NativeImage(NativeImage.Format.RGBA, width, height, false);
        DynamicTexture texture = null;
        try {
            write(image, width, height, rgba);
            texture = new DynamicTexture(image);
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
        int texture = GL11C.glGenTextures();
        int previous = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
        try (var unpack = GlPixelUnpack.tight(false)) {
            int min = crispPixelAlbedo
                    ? (mipLevels > 1 ? GL11C.GL_NEAREST_MIPMAP_NEAREST : GL11C.GL_NEAREST)
                    : (mipLevels > 1 ? GL11C.GL_LINEAR_MIPMAP_LINEAR : GL11C.GL_LINEAR);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, min);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER,
                    crispPixelAlbedo ? GL11C.GL_NEAREST : GL11C.GL_LINEAR);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_BASE_LEVEL, 0);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL12C.GL_TEXTURE_MAX_LEVEL, Math.max(0, mipLevels - 1));
            for (int level = 0; level < mipLevels; level++) {
                GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, level, GL11C.GL_RGBA8,
                        Math.max(1, width >> level), Math.max(1, height >> level), 0,
                        GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, (ByteBuffer) null);
            }
            return new LegacyGlSurfaceOutputTexture(texture);
        } catch (RuntimeException | Error failure) {
            GL11C.glDeleteTextures(texture);
            throw failure;
        } finally {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, previous);
        }
    }

    public static void attachSurfaceTextures(DynamicSurfaceAlbedoTexture albedo,
            SurfaceOutputTexture color, SurfaceOutputTexture normal, SurfaceOutputTexture specular,
            boolean crispPixelAlbedo) {
        albedo.attach(color.glId(), normal.glId(), specular.glId());
    }

    private static final class LegacyGlSurfaceOutputTexture implements SurfaceOutputTexture {
        private int id;
        private LegacyGlSurfaceOutputTexture(int id) { this.id = id; }
        @Override public int glId() { return id; }
        @Override public boolean isClosed() { return id == 0; }
        @Override public void close() {
            if (id != 0) {
                GL11C.glDeleteTextures(id);
                id = 0;
            }
        }
    }

    private static void write(NativeImage image, int width, int height, byte[] rgba) {
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int offset = (y * width + x) * 4;
                int argb = ((rgba[offset + 3] & 255) << 24) | ((rgba[offset] & 255) << 16)
                        | ((rgba[offset + 1] & 255) << 8) | (rgba[offset + 2] & 255);
                image.setPixelRGBA(x, y, argb);
            }
        }
    }
}
