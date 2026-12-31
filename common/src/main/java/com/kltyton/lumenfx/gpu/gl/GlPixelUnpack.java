package com.kltyton.lumenfx.gpu.gl;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL15C;
import org.lwjgl.opengl.GL21C;
import org.lwjgl.system.MemoryStack;

/**
 * Pixel-store state belongs to the GL context, not to a texture. An atlas upload
 * can leave row and pixel offsets that would advance even a one-pixel pointer
 * past its allocation. A bound unpack buffer would turn the pointer into an offset.
 */
public final class GlPixelUnpack implements AutoCloseable {
    private final int buffer = GL11C.glGetInteger(GL21C.GL_PIXEL_UNPACK_BUFFER_BINDING);
    private final int alignment = GL11C.glGetInteger(GL11C.GL_UNPACK_ALIGNMENT);
    private final int rowLength = GL11C.glGetInteger(GL11C.GL_UNPACK_ROW_LENGTH);
    private final int skipRows = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_ROWS);
    private final int skipPixels = GL11C.glGetInteger(GL11C.GL_UNPACK_SKIP_PIXELS);
    private final int swapBytes = GL11C.glGetInteger(GL11C.GL_UNPACK_SWAP_BYTES);
    private final int imageHeight;
    private final int skipImages;
    private final boolean layered;

    private GlPixelUnpack(boolean layered, int pbo, int row, int x, int y, int height) {
        this.layered = layered;
        imageHeight = layered ? GL11C.glGetInteger(GL12C.GL_UNPACK_IMAGE_HEIGHT) : 0;
        skipImages = layered ? GL11C.glGetInteger(GL12C.GL_UNPACK_SKIP_IMAGES) : 0;
        apply(pbo, 1, row, x, y, 0, height, 0);
    }

    public static GlPixelUnpack tight(boolean layered) {
        return new GlPixelUnpack(layered, 0, 0, 0, 0, 0);
    }

    static GlPixelUnpack fromBuffer(boolean layered, int pbo, int row, int x, int y, int height) {
        return new GlPixelUnpack(layered, pbo, Math.max(row, 0), Math.max(x, 0), Math.max(y, 0), Math.max(height, 0));
    }

    private void apply(int pbo, int align, int row, int x, int y, int swap, int height, int images) {
        GL15C.glBindBuffer(GL21C.GL_PIXEL_UNPACK_BUFFER, pbo);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ALIGNMENT, align);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_ROW_LENGTH, row);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_PIXELS, x);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SKIP_ROWS, y);
        GL11C.glPixelStorei(GL11C.GL_UNPACK_SWAP_BYTES, swap);
        if (layered) {
            GL11C.glPixelStorei(GL12C.GL_UNPACK_IMAGE_HEIGHT, height);
            GL11C.glPixelStorei(GL12C.GL_UNPACK_SKIP_IMAGES, images);
        }
    }

    @Override public void close() {
        apply(buffer, alignment, rowLength, skipPixels, skipRows, swapBytes, imageHeight, skipImages);
    }

    public static int createWhiteTexture() {
        int previous = GL11C.glGetInteger(GL11C.GL_TEXTURE_BINDING_2D);
        int texture = GL11C.glGenTextures();
        try (var unpack = tight(false); var stack = MemoryStack.stackPush()) {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, texture);
            GL11C.glTexImage2D(GL11C.GL_TEXTURE_2D, 0, GL11C.GL_RGBA8, 1, 1, 0,
                    GL11C.GL_RGBA, GL11C.GL_UNSIGNED_BYTE, stack.ints(0xFFFFFFFF));
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MIN_FILTER, GL11C.GL_NEAREST);
            GL11C.glTexParameteri(GL11C.GL_TEXTURE_2D, GL11C.GL_TEXTURE_MAG_FILTER, GL11C.GL_NEAREST);
            return texture;
        } catch (RuntimeException | Error failure) {
            GL11C.glDeleteTextures(texture);
            throw failure;
        } finally {
            GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, previous);
        }
    }
}
