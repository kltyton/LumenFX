/* Adapted from Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.kltyton.lumenfx.client.playback.mixin;

import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import com.lowdragmc.photon.client.render.PhotonShaderSources;
import com.mojang.blaze3d.shaders.ShaderType;
import net.minecraft.client.renderer.ShaderManager;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

/** Resolves Photon and legacy LumenFX particle shader variants from active pack shader sources. */
@Mixin(ShaderManager.class)
abstract class ParticleShaderSourcesMixin {
    @Inject(method = "getShader", at = @At("HEAD"), cancellable = true)
    private void lumenfx$particleShader(Identifier id, ShaderType type, CallbackInfoReturnable<String> callback) {
        if (type == ShaderType.FRAGMENT && LumenLegacyFragmentShaders.isCustomShader(id)) {
            String custom = LumenLegacyFragmentShaders.getCustomShader(id);
            if (custom != null) {
                callback.setReturnValue(custom);
                return;
            }
        }
        if (!PhotonShaderSources.isAdapted(id)) return;
        var source = PhotonShaderSources.get(id, com.kltyton.lumenfx.gpu.blaze3d.Blaze3dConversions.fromNative(type));
        if (source != null) callback.setReturnValue(source);
    }

    @Inject(method = "getShader", at = @At("RETURN"), cancellable = true)
    private void lumenfx$wrapLegacyFragmentShader(Identifier id, ShaderType type, CallbackInfoReturnable<String> callback) {
        if (type != ShaderType.FRAGMENT) return;
        String source = callback.getReturnValue();
        if (source == null) return;
        String wrapped = LumenLegacyFragmentShaders.wrapIfLegacySnippet(id, source);
        if (wrapped != source) {
            callback.setReturnValue(wrapped);
        }
    }
}
