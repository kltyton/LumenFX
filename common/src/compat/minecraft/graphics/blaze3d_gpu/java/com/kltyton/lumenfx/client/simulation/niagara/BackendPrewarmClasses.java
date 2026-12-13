package com.kltyton.lumenfx.client.simulation.niagara;

import com.kltyton.lumenfx.client.event.ClientVfxEvents;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dGpuFence;
import com.kltyton.lumenfx.gpu.blaze3d.Blaze3dRenderPass;
import java.util.List;

/** Backend-specific runtime classes prewarmed on Blaze3D / RenderPearl targets. */
final class BackendPrewarmClasses {
    static final List<Class<?>> CLASSES = List.of(
            ClientVfxEvents.class,
            Blaze3dGpuFence.class,
            Blaze3dRenderPass.class
    );

    private BackendPrewarmClasses() { }
}
