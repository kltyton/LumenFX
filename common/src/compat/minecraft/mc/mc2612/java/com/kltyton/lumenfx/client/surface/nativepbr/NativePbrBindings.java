package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceSlot;
import com.kltyton.lumenfx.host.LumenMcCompat;
import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.blaze3d.textures.GpuTexture;
import com.mojang.blaze3d.textures.GpuTextureView;
import java.util.IdentityHashMap;
import com.mojang.blaze3d.opengl.GlTexture;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;
import net.minecraft.client.renderer.texture.DynamicTexture;

/** Borrowed views are valid for a single render frame. Slot owners retain disposal responsibility. */
public final class NativePbrBindings {
    private static final IdentityHashMap<GpuTexture, Pair> VIEWS = new IdentityHashMap<>();
    private static DynamicTexture empty;
    private static Pair absent;

    public record Pair(GpuTextureView normal, GpuTextureView specular) {}

    private NativePbrBindings() {}

    static boolean separateItems() { return true; }
    static void beginFrame() { VIEWS.clear(); SodiumTerrainMaterial.atlas(0, 0); }

    public static void register(DynamicSurfaceSlot slot) {
        var texture = slot.albedoTexture();
        register(texture, texture.normalProxy(), texture.specularProxy());
    }

    static void register(AbstractTexture base, AbstractTexture normal, AbstractTexture specular) {
        if (base instanceof TextureAtlas atlas && normal.getTexture() instanceof GlTexture n
                && specular.getTexture() instanceof GlTexture s
                && TextureAtlas.LOCATION_BLOCKS.equals(atlas.location())) {
            SodiumTerrainMaterial.atlas(n.glId(), s.glId());
        }
        if (absent == null) {
            empty = LumenMcCompat.newDynamicTexture("LumenFX unbound material", new NativeImage(1, 1, true));
            absent = new Pair(empty.getTextureView(), empty.getTextureView());
        }
        VIEWS.put(base.getTexture(), new Pair(normal.getTextureView(), specular.getTextureView()));
    }

    public static boolean ready() { return NativePbrRuntime.active() && !VIEWS.isEmpty(); }

    public static Pair get(GpuTextureView albedo) {
        return albedo == null ? absent : VIEWS.getOrDefault(albedo.texture(), absent);
    }

    static void reset(boolean reload) {
        VIEWS.clear(); SodiumTerrainMaterial.atlas(0, 0);
        if (empty != null) empty.close();
        empty = null;
        absent = null;
        if (reload) NativePbrPipelines.reset();
    }
}
