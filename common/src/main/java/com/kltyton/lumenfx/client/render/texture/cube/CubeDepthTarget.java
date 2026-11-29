package com.kltyton.lumenfx.client.render.texture.cube;

import com.kltyton.lumenfx.client.render.texture.OwnedColorTarget;
import com.kltyton.lumenfx.client.render.texture.ShadowDepthTarget;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.LumenRenderPass;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.LumenVulkanBridge;
import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.Objects;
import java.util.OptionalDouble;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;

/** Six renderable face views and one sampled cube view own a single depth allocation. */
public final class CubeDepthTarget implements ShadowDepthTarget {
    public static int maximumSize() {
        LumenGpu.assertOnRenderThread();
        var device = LumenGpu.getDevice();
        var limits = device.getDeviceInfo().limits();
        int physical = limits.maxTextureSize();
        if (device.isOpenGl()) {
            physical = Math.min(physical, GL11C.glGetInteger(GL13C.GL_MAX_CUBE_MAP_TEXTURE_SIZE));
        } else if (device.isVulkan()) {
            physical = Math.min(physical, LumenVulkanBridge.require().maxCubeTextureSize(device));
        } else {
            throw new IllegalStateException("Cube depth storage has no backend adapter");
        }
        int allocation = (int) Math.min(Integer.MAX_VALUE, Math.sqrt((double) limits.maxMemoryAllocationSize() / (6 * LumenGpuFormat.D32_FLOAT.blockSize())));
        return Math.min(physical, Integer.highestOneBit(allocation));
    }

    private final LumenGpuTexture texture;
    private final LumenGpuTextureView sampled;
    private final OwnedColorTarget rasterColor;
    private final @Nullable LumenGpuTextureView[] faces = new LumenGpuTextureView[6];
    private final int size;

    public CubeDepthTarget(String label, int size) {
        LumenGpu.assertOnRenderThread();
        if (size <= 0) throw new IllegalArgumentException("Cube depth size must be positive");
        this.size = size;
        var device = LumenGpu.getDevice();
        texture = device.isOpenGl()
                ? GlCubeRenderTexture.create(device, label, LumenGpuFormat.D32_FLOAT, size)
                : device.createTexture(label, LumenGpuTexture.USAGE_RENDER_ATTACHMENT | LumenGpuTexture.USAGE_TEXTURE_BINDING
                        | LumenGpuTexture.USAGE_CUBEMAP_COMPATIBLE | LumenGpuTexture.USAGE_COPY_SRC | LumenGpuTexture.USAGE_COPY_DST,
                        LumenGpuFormat.D32_FLOAT, size, size, 6, 1);
        LumenGpuTextureView cube = null;
        OwnedColorTarget color = null;
        try {
            // The host pipeline builder supplies a color slot even for depth-only shaders; it is never written or sampled.
            color = new OwnedColorTarget(label + " raster color slot", size, size, LumenGpuFormat.R8_UNORM);
            cube = device.createTextureView(texture);
            for (int face = 0; face < 6; face++) faces[face] = CubeFaceViews.create(device, texture, face);
        } catch (RuntimeException | Error failure) {
            for (var face : faces) if (face != null) face.close();
            if (cube != null) cube.close();
            if (color != null) color.close();
            texture.close();
            throw failure;
        }
        sampled = cube;
        rasterColor = color;
    }

    public int size() { return size; }
    @Override public int viewCount() { return faces.length; }
    public LumenGpuTextureView rasterColorView() { return rasterColor.getColorTextureView(); }
    public LumenGpuTextureView sampled() { return sampled; }
    LumenGpuTexture texture() { return texture; }
    public void copyFrom(CubeDepthTarget source) { CubeDepthCopy.copy(source, this); }
    @Override public void copyFrom(ShadowDepthTarget source) {
        if (!(source instanceof CubeDepthTarget cube)) throw new IllegalArgumentException("Cube depth copy requires a cube source");
        copyFrom(cube);
    }
    public LumenGpuTextureView face(int face) {
        if (face < 0 || face >= 6) throw new IllegalArgumentException("Invalid cube face " + face);
        return Objects.requireNonNull(faces[face]);
    }
    public LumenRenderPassDescriptor descriptor(int face, double clearDepth) {
        return descriptor(face, OptionalDouble.of(clearDepth), () -> "LumenFX cube depth face " + face);
    }
    public LumenRenderPassDescriptor descriptor(int face, Supplier<String> label) {
        return descriptor(face, OptionalDouble.empty(), label);
    }
    private LumenRenderPassDescriptor descriptor(int face, OptionalDouble clearDepth, Supplier<String> label) {
        return LumenRenderPassDescriptor.create(label)
                .withColorAttachment(rasterColor.getColorTextureView())
                .withDepthAttachment(face(face), clearDepth)
                .withRenderArea(new LumenRenderPass.RenderArea(0, 0, size, size));
    }
    @Override public void close() {
        for (var face : faces) if (face != null) face.close();
        sampled.close();
        texture.close();
        rasterColor.close();
    }
}
