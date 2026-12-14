package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.client.surface.compositor.DynamicSurfaceAlbedoTexture;
import com.mojang.blaze3d.textures.GpuTexture;
import net.irisshaders.iris.pbr.loader.PBRTextureLoader;
import net.irisshaders.iris.pbr.loader.PBRTextureLoaderRegistry;
import net.irisshaders.iris.pbr.texture.PBRTextureManager;
import net.minecraft.server.packs.resources.ResourceManager;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Zero-invasion Iris LabPBR 1.3 delivery bridge for LumenFX's dynamic entity surface slots.
 *
 * <p>Registers {@link DynamicSurfaceAlbedoTexture} with Iris's public
 * {@link PBRTextureLoaderRegistry} so any shaderpack supporting entity LabPBR automatically binds
 * our GPU-composited {@code normals} and {@code specular} textures without modifying a single line
 * of shaderpack GLSL.</p>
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
            LOGGER.info("Registered DynamicSurfaceAlbedoTexture with Iris PBRTextureLoaderRegistry");
        }
    }

    /**
     * Ensures Iris's {@code TextureTracker} records {@code albedoTexture} and queues its
     * {@code PBRTextureHolder} load so {@code PBRTextureManager.onNewFrame()} populates it before
     * entities draw in the current frame.
     */
    public static void primeSlot(DynamicSurfaceAlbedoTexture albedoTexture, @Nullable GpuTexture albedoGpu, int albedoGlId) {
        ensureRegistered();
        if (albedoGlId <= 0 || !albedoTexture.isAttached()) {
            return;
        }
        // Calling getTexture() invokes Iris's MixinAbstractTexture.iris$afterGenerateId -> TextureTracker.trackTexture
        albedoTexture.getTexture();
        PBRTextureManager.INSTANCE.getOrLoadHolder(albedoGlId);
    }

    public static void onDeleteTexture(@Nullable GpuTexture albedoGpu, int glId) {
        if (glId > 0) {
            PBRTextureManager.INSTANCE.onDeleteTexture(glId);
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
            pbrTextureConsumer.acceptNormalTexture(texture.normalProxy());
            pbrTextureConsumer.acceptSpecularTexture(texture.specularProxy());
        }
    }
}
