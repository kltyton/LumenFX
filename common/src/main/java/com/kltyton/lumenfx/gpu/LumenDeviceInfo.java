package com.kltyton.lumenfx.gpu;

import com.kltyton.lumenfx.gpu.texture.LumenGpuFormat;
import java.util.Set;

/** Backend-agnostic GPU capabilities, limits, and feature flags. */
public record LumenDeviceInfo(String name, String vendorName, String driverInfo, boolean isZZeroToOne,
                              String backendName, float timestampPeriod, Limits limits, Features features,
                              Set<String> underlyingExtensions) {
    public record Limits(int maxAnisotropy, int minUniformOffsetAlignment, int maxTextureSize,
                         long maxMemoryAllocationSize, int maxMultiDrawDirectInterleavedDrawCount,
                         int maxColorAttachments) {
        public int maxTextureSizeForFormat(LumenGpuFormat format) {
            return maxTextureSize;
        }
    }

    public record Features(boolean shaderDrawParameters, boolean multiDrawDirectInterleaved,
                           boolean multiDrawDirectSeparate, boolean multiDrawIndirect,
                           boolean drawIndirect, boolean nonZeroFirstInstance, boolean persistentMapping) { }
}
