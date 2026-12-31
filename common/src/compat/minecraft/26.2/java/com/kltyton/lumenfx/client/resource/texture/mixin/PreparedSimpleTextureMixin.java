package com.kltyton.lumenfx.client.resource.texture.mixin;

import com.kltyton.lumenfx.client.resource.texture.VanillaImageDecode;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import java.io.IOException;
import net.minecraft.client.renderer.texture.SimpleTexture;
import net.minecraft.client.renderer.texture.TextureContents;
import net.minecraft.resources.Identifier;
import net.minecraft.server.packs.resources.ResourceManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * There is no public decoded-content argument on getTexture. Replacing getTexture or registering
 * a SimpleTexture ahead of it bypasses the host's custom/animated texture selection and warnings.
 */
@Mixin(SimpleTexture.class)
abstract class PreparedSimpleTextureMixin {
    @WrapOperation(method = "loadContents", at = @At(value = "INVOKE", target =
            "Lnet/minecraft/client/renderer/texture/TextureContents;load(Lnet/minecraft/server/packs/resources/ResourceManager;Lnet/minecraft/resources/Identifier;)Lnet/minecraft/client/renderer/texture/TextureContents;"))
    private TextureContents lumenfx$usePreparedImage(ResourceManager resources, Identifier id,
                                                      Operation<TextureContents> original) throws IOException {
        if (((Object) this).getClass() == SimpleTexture.class) {
            TextureContents image = VanillaImageDecode.take(resources, id);
            if (image != null) return image;
        }
        return original.call(resources, id);
    }
}
