package com.kltyton.lumenfx.client.render.texture.cube;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.util.Objects;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL42C;
import org.lwjgl.opengl.GL43C;

/** Copies the actual six depth layers using the host device and command stream. */
public final class CubeDepthCopy {
    private CubeDepthCopy() { }

    static void copy(CubeDepthTarget source, CubeDepthTarget destination) {
        LumenGpu.assertOnRenderThread();
        LumenGpuTexture input = source.texture(), output = destination.texture();
        if (input.isClosed() || output.isClosed()) throw new IllegalStateException("Cannot copy a closed cube-depth image");
        if (source.size() != destination.size()) throw new IllegalArgumentException("Cube-depth copy requires equal source and destination dimensions");
        if ((input.usage() & LumenGpuTexture.USAGE_COPY_SRC) == 0 || (output.usage() & LumenGpuTexture.USAGE_COPY_DST) == 0)
            throw new IllegalArgumentException("Cube-depth image is missing its required transfer usage");
        if (source == destination) return;
        var device = LumenGpu.getDevice();
        if (device.isOpenGl() && input.glHandle() != 0 && output.glHandle() != 0) {
            int barriers = GL42C.GL_FRAMEBUFFER_BARRIER_BIT | GL42C.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT;
            GL42C.glMemoryBarrier(barriers);
            GL43C.glCopyImageSubData(input.glHandle(), GL13C.GL_TEXTURE_CUBE_MAP, 0, 0, 0, 0,
                    output.glHandle(), GL13C.GL_TEXTURE_CUBE_MAP, 0, 0, 0, 0, source.size(), source.size(), 6);
            GL42C.glMemoryBarrier(barriers);
        } else if (device.isVulkan()) {
            LumenVulkanBridge.require().copyCubeDepth(device, input, output, source.size());
        } else {
            throw new IllegalStateException("Cube-depth images do not belong to the active graphics backend");
        }
    }

    /** Copies all six cube layers into the caller's six independent atlas squares in one backend batch. */
    public static void copyToAtlas(CubeDepthTarget source, LumenGpuTexture destination, int[] x, int[] y) {
        LumenGpu.assertOnRenderThread();
        Objects.requireNonNull(source);
        Objects.requireNonNull(destination);
        if (x.length != 6 || y.length != 6) throw new IllegalArgumentException("Cube-depth atlas copies require six face rectangles");
        LumenGpuTexture input = source.texture();
        if (input.isClosed() || destination.isClosed()) throw new IllegalStateException("Cannot copy a closed depth image into an atlas");
        if (input.getFormat() != LumenGpuFormat.D32_FLOAT || destination.getFormat() != LumenGpuFormat.D32_FLOAT
                || destination.getDepthOrLayers() != 1)
            throw new IllegalArgumentException("Cube-depth atlas copies require D32 cube layers and a single-layer D32 atlas");
        if ((input.usage() & LumenGpuTexture.USAGE_COPY_SRC) == 0 || (destination.usage() & LumenGpuTexture.USAGE_COPY_DST) == 0)
            throw new IllegalArgumentException("Cube-depth atlas images are missing their required transfer usage");
        int size = source.size();
        int width = destination.getWidth(0), height = destination.getHeight(0);
        for (int face = 0; face < 6; face++) {
            if (x[face] < 0 || y[face] < 0 || (long) x[face] + size > width || (long) y[face] + size > height)
                throw new IllegalArgumentException("Cube-depth face rectangle lies outside the destination atlas");
        }
        var device = LumenGpu.getDevice();
        if (device.isOpenGl() && input.glHandle() != 0 && destination.glHandle() != 0) {
            int barriers = GL42C.GL_FRAMEBUFFER_BARRIER_BIT | GL42C.GL_TEXTURE_UPDATE_BARRIER_BIT | GL42C.GL_TEXTURE_FETCH_BARRIER_BIT;
            GL42C.glMemoryBarrier(barriers);
            for (int face = 0; face < 6; face++) {
                GL43C.glCopyImageSubData(input.glHandle(), GL13C.GL_TEXTURE_CUBE_MAP, 0, 0, 0, face,
                        destination.glHandle(), GL11C.GL_TEXTURE_2D, 0, x[face], y[face], 0, size, size, 1);
            }
            GL42C.glMemoryBarrier(barriers);
        } else if (device.isVulkan()) {
            LumenVulkanBridge.require().copyCubeDepthToAtlas(device, input, destination, size, x, y);
        } else {
            throw new IllegalStateException("Cube-depth images do not belong to the active graphics backend");
        }
    }
}
