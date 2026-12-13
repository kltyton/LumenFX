package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import java.util.function.Supplier;
import net.minecraft.resources.Identifier;
import com.mojang.blaze3d.textures.GpuSampler;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(targets = "net.minecraft.client.renderer.rendertype.RenderSetup$TextureBinding")
public interface RenderSetupTextureBindingAccess {
    @Accessor("location") Identifier lumenfx$getLocation();
    @Accessor("sampler") Supplier<@Nullable GpuSampler> lumenfx$getSampler();
}
