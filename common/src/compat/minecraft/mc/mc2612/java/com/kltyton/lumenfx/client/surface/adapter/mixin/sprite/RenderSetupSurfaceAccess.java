package com.kltyton.lumenfx.client.surface.adapter.mixin.sprite;

import java.util.Map;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.OutputTarget;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

@Mixin(RenderSetup.class)
public interface RenderSetupSurfaceAccess {
    @Accessor("pipeline") RenderPipeline lumenfx$getPipeline();
    @Accessor("textures") Map<String, Object> lumenfx$getTextures();
    @Accessor("textureTransform") TextureTransform lumenfx$getTextureTransform();
    @Accessor("outputTarget") OutputTarget lumenfx$getOutputTarget();
    @Accessor("outlineProperty") RenderSetup.OutlineProperty lumenfx$getOutlineProperty();
    @Accessor("useLightmap") boolean lumenfx$usesLightmap();
    @Accessor("useOverlay") boolean lumenfx$usesOverlay();
    @Accessor("affectsCrumbling") boolean lumenfx$affectsCrumbling();
    @Accessor("sortOnUpload") boolean lumenfx$sortOnUpload();
    @Accessor("layeringTransform") LayeringTransform lumenfx$getLayeringTransform();
}
