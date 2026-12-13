package com.kltyton.lumenfx.client.surface.adapter.mixin;

import net.minecraft.client.renderer.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderType.class)
public interface LegacyRenderTypePropertiesAccess {
    @Accessor("sortOnUpload") boolean lumenfx$sortOnUpload();
}
