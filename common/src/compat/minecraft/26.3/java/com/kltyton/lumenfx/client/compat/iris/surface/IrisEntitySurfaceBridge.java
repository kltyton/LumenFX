package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceAlbedoTexture;
import com.mojang.renderpearl.api.textures.GpuTexture;
import net.irisshaders.iris.pbr.loader.PBRTextureLoader;
import net.irisshaders.iris.pbr.loader.PBRTextureLoaderRegistry;
import net.irisshaders.iris.pbr.texture.PBRTextureManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Registers LumenFX dynamic entity surface slots with Iris 1.12+'s RenderPearl {@link PBRTextureManager},
 * delivering normal and specular LabPBR textures identically on both Vulkan and OpenGL.
 */
public final class IrisEntitySurfaceBridge {
    private static final Logger LOGGER = LoggerFactory.getLogger("LumenFX/IrisSurface");
    private static volatile boolean loaderRegistered;

    public static void ensureRegistered() {
        if (loaderRegistered) {
            return;
        }
        synchronized (IrisEntitySurfaceBridge.class) {
            if (loaderRegistered) {
                return;
            }
            PBRTextureLoaderRegistry.INSTANCE.register(
                    DynamicSurfaceAlbedoTexture.class,
                    new DynamicSurfacePbrLoader());
            loaderRegistered = true;
            LOGGER.info("Registered DynamicSurfaceAlbedoTexture with Iris 1.12+ PBRTextureLoaderRegistry");
        }
    }

    public static void primeSlot(DynamicSurfaceAlbedoTexture albedoTexture, @Nullable GpuTexture albedoGpu, int albedoGlId) {
        ensureRegistered();
        if (albedoGpu == null || !albedoTexture.isAttached()) {
            return;
        }
        albedoTexture.getTexture();
        PBRTextureManager.INSTANCE.getOrLoadHolder(albedoGpu);
    }

    public static void onDeleteTexture(@Nullable GpuTexture albedoGpu, int glId) {
        if (albedoGpu != null) {
            PBRTextureManager.INSTANCE.onDeleteTexture(albedoGpu);
        }
    }

    private static final class DynamicSurfacePbrLoader implements PBRTextureLoader<DynamicSurfaceAlbedoTexture> {
        @Override
        public void load(
                DynamicSurfaceAlbedoTexture texture,
                ResourceManager resourceManager,
                PBRTextureConsumer pbrTextureConsumer) {
            if (!texture.isAttached()) {
                return;
            }
            // A native (non-Iris) slot only borrows albedo. Never replace Iris's default maps
            // with detached proxies during a shader pack transition.
            if (texture.normalProxy().isAttached()) pbrTextureConsumer.acceptNormalTexture(texture.normalProxy());
            if (texture.specularProxy().isAttached()) pbrTextureConsumer.acceptSpecularTexture(texture.specularProxy());
        }
    }
}
