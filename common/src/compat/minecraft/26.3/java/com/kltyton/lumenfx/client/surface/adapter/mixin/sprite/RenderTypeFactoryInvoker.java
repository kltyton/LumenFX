package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Invokes the package-private 26.1.2 RenderType factory without widening vanilla access. */
@Mixin(RenderType.class)
public interface RenderTypeFactoryInvoker {
    @Invoker("create")
    static RenderType lumenfx$create(String name, RenderSetup setup) {
        throw new AssertionError();
    }
}
