package com.kltyton.lumenfx.gpu.blaze3d;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.Arrays;
import java.util.HashMap;

/** The host format enum can be extended by other mods before the first texture is created. */
final class Blaze3dFormatTable<T extends Enum<T>> {
    private final T[] toNative;
    private final LumenGpuFormat[] fromNative;

    Blaze3dFormatTable(T[] nativeFormats) {
        var formats = LumenGpuFormat.values();
        toNative = Arrays.copyOf(nativeFormats, formats.length);
        Arrays.fill(toNative, null);
        fromNative = new LumenGpuFormat[nativeFormats.length];
        var supported = new HashMap<String, LumenGpuFormat>();
        for (var format : formats) {
            supported.put(format.name(), format);
        }
        supported.put("IRIS_RGB565_UNORM", LumenGpuFormat.RGB565_UNORM);
        supported.put("IRIS_RGB5A1_UNORM", LumenGpuFormat.RGB5A1_UNORM);
        supported.put("IRIS_RGBA4_UNORM", LumenGpuFormat.RGBA4_UNORM);
        supported.put("IRIS_RGB9E5_FLOAT", LumenGpuFormat.RGB9E5_FLOAT);
        for (var host : nativeFormats) {
            var format = supported.get(host.name());
            if (format == null) continue;
            fromNative[host.ordinal()] = format;
            if (toNative[format.ordinal()] == null || format.name().equals(host.name())) {
                toNative[format.ordinal()] = host;
            }
        }
    }

    T toNative(LumenGpuFormat format) {
        T nativeFormat = toNative[format.ordinal()];
        if (nativeFormat == null) throw new IllegalArgumentException("GPU format unavailable on this host: " + format);
        return nativeFormat;
    }

    LumenGpuFormat fromNative(T nativeFormat) {
        var format = fromNative[nativeFormat.ordinal()];
        if (format == null) throw new IllegalArgumentException("Unsupported native GPU format: " + nativeFormat);
        return format;
    }
}
