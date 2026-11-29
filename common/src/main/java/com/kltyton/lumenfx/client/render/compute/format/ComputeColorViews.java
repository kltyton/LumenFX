package com.kltyton.lumenfx.client.render.compute.format;

import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTextureView;
import java.util.function.Supplier;

/** A linear UAV and an sRGB SRV share one mutable-format RGBA8 allocation. */
public final class ComputeColorViews {
    private static final ThreadLocal<Boolean> SRGB_ALLOCATION = new ThreadLocal<>();
    private static final ThreadLocal<Integer> SRGB_VIEW_USAGE = new ThreadLocal<>();
    private ComputeColorViews() { }

    public static <T> T withSrgbAllocation(Supplier<T> create) {
        Boolean previous = SRGB_ALLOCATION.get();
        SRGB_ALLOCATION.set(true);
        try { return create.get(); }
        finally { if (previous == null) SRGB_ALLOCATION.remove(); else SRGB_ALLOCATION.set(previous); }
    }

    public static <T> T withSrgbViewUsage(int usage, Supplier<T> create) {
        Integer previous = SRGB_VIEW_USAGE.get();
        SRGB_VIEW_USAGE.set(usage);
        try { return create.get(); }
        finally { if (previous == null) SRGB_VIEW_USAGE.remove(); else SRGB_VIEW_USAGE.set(previous); }
    }

    public static boolean mutableSrgbAllocation() { return Boolean.TRUE.equals(SRGB_ALLOCATION.get()); }
    public static int srgbViewUsage() { Integer usage = SRGB_VIEW_USAGE.get(); return usage == null ? 0 : usage; }
    public static boolean isSrgb(LumenGpuTextureView view) { return view != null && view.isSrgbAlias(); }

    public static LumenGpuTextureView cubeView(LumenGpuTexture texture, int mips) {
        return LumenGpu.getDevice().createSrgbTextureView(texture, 0, mips, true);
    }

    public static LumenGpuTextureView colorView(LumenGpuTexture texture, int baseMip, int mips, boolean srgb) {
        var device = LumenGpu.getDevice();
        if (!srgb) return device.createTextureView(texture, baseMip, mips);
        return device.createSrgbTextureView(texture, baseMip, mips, false);
    }
}
