package com.kltyton.lumenfx.client.surface.nativepbr;

import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceSlot;
import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import net.minecraft.client.renderer.texture.AbstractTexture;
import net.minecraft.client.renderer.texture.TextureAtlas;

public final class NativePbrBindings {
    public record Pair(int normal, int specular) {}
    private static final Int2ObjectOpenHashMap<Pair> MAPS = new Int2ObjectOpenHashMap<>();

    private NativePbrBindings() {}

    static boolean separateItems() { return false; }
    static void beginFrame() { MAPS.clear(); SodiumTerrainMaterial.atlas(0, 0); }
    static void reset(boolean reload) { MAPS.clear(); SodiumTerrainMaterial.atlas(0, 0); }

    public static void register(DynamicSurfaceSlot slot) {
        MAPS.put(slot.albedoGlId(), new Pair(slot.normalGlId(), slot.specularGlId()));
    }

    static void register(AbstractTexture base, AbstractTexture normal, AbstractTexture specular) {
        if (base instanceof TextureAtlas) SodiumTerrainMaterial.atlas(normal.getId(), specular.getId());
        MAPS.put(base.getId(), new Pair(normal.getId(), specular.getId()));
    }

    public static Pair get(int texture) {
        return NativePbrRuntime.active() && texture > 0 ? MAPS.get(texture) : null;
    }
}
