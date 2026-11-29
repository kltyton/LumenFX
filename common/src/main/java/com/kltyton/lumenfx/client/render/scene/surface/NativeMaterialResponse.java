package com.kltyton.lumenfx.client.render.scene.surface;

import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;

/** Tinted material RGB and affine native responses; base alpha is zero or one plus the overlay weight. */
public record NativeMaterialResponse(LumenGpuTextureView base, LumenGpuTextureView zero, LumenGpuTextureView unit) { }
