/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.gameobject.emitter.data.material.kila;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenAddressMode;
import com.kltyton.lumenfx.gpu.texture.LumenFilterMode;
import com.kltyton.lumenfx.gpu.texture.LumenGpuSampler;

/**
 * The GPU sampler a {@link KilaTexture} reads through: its filter, and its wrap on each axis. No mipmaps, as the shared
 * samplers Kila uses otherwise. {@link LumenAddressMode} has no mirrored repeat, so a mirroring axis samples clamped and
 * {@code kila_wrap} folds its coordinate ({@link KilaTexture#FLAG_MIRROR_U}): the same on either backend.
 */
public final class KilaSamplers {
    private KilaSamplers() {
    }

    public static LumenGpuSampler of(KilaTexture texture) {
        var filter = texture.nearest ? LumenFilterMode.NEAREST : LumenFilterMode.LINEAR;
        return LumenGpu.getSamplerCache().getSampler(address(texture.wrapU), address(texture.wrapV), filter, filter,
                false);
    }

    /** Clamp for a baked gradient: its ends must not wrap round to each other. */
    public static LumenGpuSampler gradient() {
        return LumenGpu.getSamplerCache().getClampToEdge(LumenFilterMode.LINEAR);
    }

    private static LumenAddressMode address(KilaTexture.Wrap wrap) {
        return wrap.sampled() == KilaTexture.Wrap.REPEAT ? LumenAddressMode.REPEAT : LumenAddressMode.CLAMP_TO_EDGE;
    }
}
