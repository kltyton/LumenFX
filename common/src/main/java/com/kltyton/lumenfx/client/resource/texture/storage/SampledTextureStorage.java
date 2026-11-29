package com.kltyton.lumenfx.client.resource.texture.storage;

import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;

/** Physical storage of a sample-only image that has no equivalent in the host's GpuFormat enum. */
public interface SampledTextureStorage {
    NativeTextureStorage sampledStorage();
    default boolean cubeArray() { return false; }

    static boolean isCubeArray(LumenGpuTexture texture) {
        if (texture.isCubeArray()) return true;
        return texture instanceof SampledTextureStorage source && source.cubeArray();
    }

    static boolean isCubeArray(Object texture) {
        if (texture instanceof LumenGpuTexture hal) return isCubeArray(hal);
        return texture instanceof SampledTextureStorage source && source.cubeArray();
    }

    static NativeTextureStorage storageOf(LumenGpuTexture texture) {
        Object meta = texture.sampledStorageMetadata();
        if (meta instanceof NativeTextureStorage storage) return storage;
        if (texture instanceof SampledTextureStorage source) return source.sampledStorage();
        return null;
    }
}
