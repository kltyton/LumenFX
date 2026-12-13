package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceAlbedoTexture;
import net.irisshaders.iris.texture.pbr.PBRTextureManager;
import net.irisshaders.iris.texture.pbr.loader.PBRTextureLoader;
import net.irisshaders.iris.texture.pbr.loader.PBRTextureLoaderRegistry;
import net.minecraft.server.packs.resources.ResourceManager;

/** Iris/Oculus 1.7 PBR loader bridge for dynamically composed entity LabPBR textures. */
public final class IrisEntitySurfaceBridge {
    private static boolean registered;
    private IrisEntitySurfaceBridge() { }

    public static void ensureRegistered() {
        if (registered) return;
        PBRTextureLoaderRegistry.INSTANCE.register(DynamicSurfaceAlbedoTexture.class, new Loader());
        registered = true;
    }

    public static void primeSlot(DynamicSurfaceAlbedoTexture texture, int glId) {
        ensureRegistered();
        if (glId > 0 && texture.isAttached()) {
            texture.getId();
            PBRTextureManager.INSTANCE.getOrLoadHolder(glId);
        }
    }

    public static void onDeleteTexture(int glId) {
        if (glId > 0) PBRTextureManager.INSTANCE.onDeleteTexture(glId);
    }

    private static final class Loader implements PBRTextureLoader<DynamicSurfaceAlbedoTexture> {
        @Override public void load(DynamicSurfaceAlbedoTexture texture, ResourceManager manager,
                PBRTextureConsumer consumer) {
            if (texture.isAttached()) {
                consumer.acceptNormalTexture(texture.normalProxy());
                consumer.acceptSpecularTexture(texture.specularProxy());
            }
        }
    }
}
