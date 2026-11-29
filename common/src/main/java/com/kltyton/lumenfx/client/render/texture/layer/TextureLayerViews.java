package com.kltyton.lumenfx.client.render.texture.layer;

import com.kltyton.lumenfx.client.render.compute.ComputeTexture;
import com.kltyton.lumenfx.gpu.LumenGpuDevice;
import com.kltyton.lumenfx.gpu.LumenRenderPassDescriptor;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import org.jspecify.annotations.Nullable;

/** Scoped layer selection for the host's GL and Vulkan texture-view constructors. */
public final class TextureLayerViews {
    public record Selection(LumenGpuTexture texture, int first, int count, boolean array) { }
    private static final ThreadLocal<Selection> SELECTION = new ThreadLocal<>();

    private TextureLayerViews() { }

    public static @Nullable Selection creating(Object texture) {
        var selection = SELECTION.get();
        if (selection == null) return null;
        return (selection.texture() == texture || selection.texture().nativeHandle() == texture) ? selection : null;
    }

    public static LumenGpuTextureView createLayer(LumenGpuDevice device, LumenGpuTexture texture, int layer, int mip) {
        if (layer < 0 || layer >= texture.getDepthOrLayers() || mip < 0 || mip >= texture.getMipLevels())
            throw new IllegalArgumentException("Image view layer or mip is out of range");
        var previous = SELECTION.get();
        SELECTION.set(new Selection(texture, layer, 1, false));
        try {
            return device.createLayerTextureView(texture, mip, 1, layer);
        } finally {
            if (previous == null) SELECTION.remove();
            else SELECTION.set(previous);
        }
    }

    public static LumenGpuTextureView createArray(LumenGpuDevice device, ComputeTexture texture) {
        if (!texture.isArray()) throw new IllegalArgumentException("A physical texture array is required");
        var previous = SELECTION.get();
        SELECTION.set(new Selection(texture.texture(), 0, texture.layers(), true));
        try {
            return device.createArrayTextureView(texture.texture(), 0, texture.texture().getMipLevels());
        } finally {
            if (previous == null) SELECTION.remove();
            else SELECTION.set(previous);
        }
    }

    public static int attachmentLayers(Object texture, Object descriptor, int original) {
        if (descriptor instanceof LumenRenderPassDescriptor halDesc) {
            return attachmentLayersHal(texture, halDesc, original);
        }
        return original;
    }

    private static int attachmentLayersHal(Object texture, LumenRenderPassDescriptor descriptor, int original) {
        boolean selected = false;
        for (var attachment : descriptor.colorAttachments()) {
            if (attachment == null || attachment.textureView() == null) continue;
            LumenGpuTexture t = attachment.textureView().texture();
            if (t != texture && t.nativeHandle() != texture) continue;
            if (!singleLayer(attachment.textureView(), original)) return original;
            selected = true;
        }
        var depth = descriptor.depthAttachment();
        if (depth != null && depth.textureView() != null) {
            LumenGpuTexture t = depth.textureView().texture();
            if (t == texture || t.nativeHandle() == texture) {
                if (!singleLayer(depth.textureView(), original)) return original;
                selected = true;
            }
        }
        return selected ? 1 : original;
    }

    private static boolean singleLayer(LumenGpuTextureView view, int layers) {
        return !view.samplesImageArray() && view.selectedImageLayer() >= 0 && view.selectedImageLayer() < layers;
    }
}
