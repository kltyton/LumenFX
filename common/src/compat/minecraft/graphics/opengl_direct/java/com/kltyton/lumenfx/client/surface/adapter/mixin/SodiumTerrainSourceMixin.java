package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrShader;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** These Sodium versions compile terrain outside Minecraft's program and pipeline loaders. */
@Pseudo
@Mixin(targets = {
        "net.caffeinemc.mods.sodium.client.gl.shader.ShaderLoader",
        "me.jellysquid.mods.sodium.client.gl.shader.ShaderLoader"
}, remap = false)
abstract class SodiumTerrainSourceMixin {
    @Inject(method = "getShaderSource", at = @At("RETURN"), cancellable = true, require = 0)
    private static void lumenfx$terrainSource(Identifier name, CallbackInfoReturnable<String> cir) {
        if (!"sodium".equals(name.getNamespace())) return;
        String source = cir.getReturnValue();
        String patched = switch (name.getPath()) {
            case "blocks/block_layer_opaque.vsh" -> NativePbrShader.vertex(source);
            case "blocks/block_layer_opaque.fsh" -> NativePbrShader.sodiumOpenGlFragment(source);
            default -> source;
        };
        if (patched != source) cir.setReturnValue(patched);
    }
}
