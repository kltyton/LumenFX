package com.kltyton.lumenfx.client.render.light.shadow.geometry;

import com.kltyton.lumenfx.client.render.light.shadow.ShadowRasterViews;
import com.kltyton.lumenfx.client.render.texture.ShadowDepthTarget;
import com.kltyton.lumenfx.gpu.texture.LumenGpuTexture;
import java.util.Set;

/** OpenGL-direct counterpart: particle & terrain shadows run natively; MC 26.2 feature shadows are a no-op. */
public final class DynamicPointShadowRenderer implements AutoCloseable {
    public void draw(DynamicShadowScene.Frame scene, ShadowDepthTarget target, ShadowRasterViews matrices,
                     Set<LumenGpuTexture> worldDepths) { }

    public void drawView(DynamicShadowScene.Frame scene, ShadowDepthTarget target, ShadowRasterViews matrices,
                         Set<LumenGpuTexture> worldDepths, int view) { }

    public void endFrame() { }

    @Override
    public void close() { }
}
