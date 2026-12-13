package com.kltyton.lumenfx.client.surface.adapter.mixin;

import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

/** Read-only model geometry access for one-time static mesh baking. */
@Mixin(ModelPart.class)
public interface ModelPartSurfaceAccess {
    @Accessor("cubes") List<ModelPart.Cube> lumenfx$getCubes();

    @Accessor("children") Map<String, ModelPart> lumenfx$getChildren();
}
