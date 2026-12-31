package com.kltyton.lumenfx.client.render.gpu;

import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.playback.EffectTeardown;
import com.kltyton.lumenfx.client.render.material.overlay.MaterialSlotOverlayRegistry;
import com.kltyton.lumenfx.client.resource.texture.EffectTextures;
import com.kltyton.lumenfx.client.surface.EntitySurfaceCoordinator;
import com.kltyton.lumenfx.client.surface.IrisSurfaceCompat;
import com.kltyton.lumenfx.gpu.LumenGpu;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dLumenGpuBackend;

/** Terminal renderer shutdown, while the host device still accepts deferred destruction. */
public final class RendererShutdown {
    private RendererShutdown() {}

    public static void release() {
        try (var teardown = new EffectTeardown()) {
            // Loader shutdown events precede the disconnect screen, which can draw another
            // frame and allocate new PBR atlas textures. GameRenderer.close follows that frame.
            teardown.run(EntitySurfaceCoordinator::shutdown);
            teardown.run(IrisSurfaceCompat::releaseResources);
            teardown.run(VfxEngine.INSTANCE::releaseRenderResources);
            teardown.run(EffectTextures::clear);
            teardown.run(MaterialSlotOverlayRegistry::close);
            teardown.run(LumenGpuTexturePool::disposeSceneDepth);
            teardown.run(LumenGpu::releaseSharedCaches);
            // A final frame may never poll its fences. Native close still defers destruction
            // until GPU work completes, without running callbacks owned by the host or other mods.
            for (var buffer : Blaze3dLumenGpuBackend.remainingBuffers()) {
                teardown.run(buffer::close);
            }
        }
    }
}
