package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderType.class)
public interface RenderTypeSurfaceAccess {
    @Accessor("state") RenderSetup lumenfx$getState();
}
