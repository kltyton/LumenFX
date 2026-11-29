package com.kltyton.lumenfx.client.render.compute.format;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.resource.texture.storage.SampledTextureStorage;

/** Floating sampler inputs accept normalized and floating color formats, never integer or depth aspects. */
public final class SampledTextureFormats {
    private SampledTextureFormats() { }

    public static boolean floatingColor(LumenGpuTexture texture) {
        var storage = SampledTextureStorage.storageOf(texture);
        return storage != null ? storage.format().floatingColor() : floatingColor(texture.getFormat());
    }

    public static boolean accepts(ShaderBinding.SampledTexture binding, LumenGpuTexture texture) {
        return SampledTextureStorage.storageOf(texture) != null ? binding.dynamicFloatFormat() && floatingColor(texture)
                : binding.accepts(texture.getFormat());
    }

    public static String describe(LumenGpuTexture texture) {
        var storage = SampledTextureStorage.storageOf(texture);
        return storage != null ? storage.toString() : texture.getFormat().name();
    }

    public static boolean floatingColor(LumenGpuFormat format) {
        if (!format.hasColorAspect()) return false;
        return switch (format.componentType()) {
            case UNORM_8, SNORM_8, UNORM_16, SNORM_16, FLOAT_16, FLOAT_32 -> true;
            case OPAQUE_32 -> format == LumenGpuFormat.RGB10A2_UNORM || format == LumenGpuFormat.RG11B10_FLOAT;
            default -> false;
        };
    }
}
