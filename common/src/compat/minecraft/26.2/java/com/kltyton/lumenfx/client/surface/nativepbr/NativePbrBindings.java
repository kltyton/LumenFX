package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.SurfaceMaterialPreset;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceCompositor;
import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceSlot;
import com.mojang.blaze3d.platform.NativeImage;
import java.util.EnumMap;
import net.minecraft.resources.Identifier;
import com.kltyton.lumenfx.host.LumenMcCompat;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.IdentityHashMap;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.DynamicTexture;

/** Borrowed views are valid for a single render frame. Slot owners retain disposal responsibility. */
public final class NativePbrBindings {
    private static final IdentityHashMap<GpuTextureView, Pair> VIEWS = new IdentityHashMap<>();
    private static DynamicTexture empty;
    private static Pair absent;

    public record Pair(GpuTextureView normal, GpuTextureView specular) {}

    private NativePbrBindings() {}

    static boolean separateItems() { return true; }
    static void beginFrame() { VIEWS.clear(); }

    private static final EnumMap<SurfaceMaterialPreset, DynamicTexture> PRESETS =
            new EnumMap<>(SurfaceMaterialPreset.class);

    public static void register(DynamicSurfaceSlot slot, EntitySurfaceProfile profile, Identifier base) {
        if (!slot.borrowsAlbedo() || !slot.hasCachedMaps() || !slot.hasRenderedContent()) {
            var color = DynamicSurfaceCompositor.resolveTexture(profile.albedoOverride() != null ? profile.albedoOverride() : base);
            if (color.gpuTexture() == null) return;
            slot.useNativeView(color.gpuTexture(), profile.crispPixelAlbedo());
            var normal = DynamicSurfaceCompositor.resolveTexture(slot.normalSource());
            var spec = DynamicSurfaceCompositor.resolveTexture(profile.specularMapFor(base));
            var none = DynamicSurfaceCompositor.resolveTexture(null);
            slot.cacheResolvedMaps(color.width(), color.height(), none, spec, normal, none);
        }
        ensureEmpty();
        GpuTextureView normal = slot.cachedNormView(), spec = slot.cachedSpecView();
        if (spec == null && profile.materialPreset().shaderId() != 0) {
            spec = PRESETS.computeIfAbsent(profile.materialPreset(), NativePbrBindings::constant).getTextureView();
        }
        VIEWS.put(slot.albedoTexture().getTextureView(), new Pair(normal == null ? absent.normal : normal,
                spec == null ? absent.specular : spec));
    }

    private static DynamicTexture constant(SurfaceMaterialPreset preset) {
        NativeImage image = new NativeImage(2, 1, false);
        for (int x = 0; x < 2; x++) {
            LumenMcCompat.setNativePixelRgba(image, x, 0, Math.round(preset.perceptualSmoothness() * 255),
                    preset.labPbrF0(), preset.porosity(), 255);
        }
        return LumenMcCompat.newDynamicTexture("LumenFX PBR material parameter", image);
    }

    private static void ensureEmpty() {
        if (absent == null) {
            empty = LumenMcCompat.newDynamicTexture("LumenFX unbound material", new NativeImage(1, 1, true));
            absent = new Pair(empty.getTextureView(), empty.getTextureView());
        }
    }

    static void register(AbstractTexture base, AbstractTexture normal, AbstractTexture specular) {
        ensureEmpty();
        VIEWS.put(base.getTextureView(), new Pair(normal.getTextureView(), specular.getTextureView()));
    }

    public static boolean ready() { return NativePbrRuntime.active() && !VIEWS.isEmpty(); }

    public static Pair get(GpuTextureView albedo) {
        return albedo == null ? absent : VIEWS.getOrDefault(albedo, absent);
    }

    static void reset(boolean reload) {
        VIEWS.clear();
        PRESETS.values().forEach(DynamicTexture::close);
        PRESETS.clear();
        if (empty != null) empty.close();
        empty = null;
        absent = null;
        if (reload) NativePbrPipelines.reset();
    }
}
