package com.kltyton.lumenfx.client.surface.adapter.mixin;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrBindings;
import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrShader;
import com.mojang.blaze3d.systems.RenderSystem;
import java.util.List;
import java.util.Map;
import net.minecraft.client.renderer.ShaderInstance;
import net.minecraft.client.renderer.texture.AbstractTexture;
import org.lwjgl.opengl.GL20C;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.gen.Accessor;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Let ShaderInstance allocate and unbind its own sampler units. Never reserve global GL state. */
@Mixin(ShaderInstance.class)
abstract class NativePbrShaderInstanceMixin {
    @Accessor("samplerNames") abstract List<String> lumenfx$samplerNames();
    @Accessor("samplerMap") abstract Map<String, Object> lumenfx$samplerMap();
    @Unique private int lumenfx$location = -1;
    @Unique private boolean lumenfx$active;
    @Unique private boolean lumenfx$changed;

    @Inject(method = "updateLocations", at = @At("HEAD"))
    private void lumenfx$locate(CallbackInfo ci) {
        ShaderInstance self = (ShaderInstance) (Object) this;
        if (!NativePbrShader.legacy(self.getName())) return;
        lumenfx$location = GL20C.glGetUniformLocation(self.getId(), "LfxPbrActive");
        if (lumenfx$location >= 0) {
            lumenfx$samplerNames().add("LfxPbrNormal");
            lumenfx$samplerNames().add("LfxPbrSpecular");
        }
    }

    @Inject(method = "apply", at = @At("HEAD"))
    private void lumenfx$bind(CallbackInfo ci) {
        if (lumenfx$location < 0) return;
        Map<String, Object> samplers = lumenfx$samplerMap();
        Object base = samplers.get("Sampler0");
        int id = base instanceof Integer value ? value : base instanceof AbstractTexture texture
                ? texture.getId() : RenderSystem.getShaderTexture(0);
        var pair = NativePbrBindings.get(id);
        lumenfx$changed = (pair != null) != lumenfx$active;
        lumenfx$active = pair != null;
        if (pair != null) {
            samplers.put("LfxPbrNormal", pair.normal());
            samplers.put("LfxPbrSpecular", pair.specular());
        } else if (lumenfx$changed) {
            samplers.remove("LfxPbrNormal");
            samplers.remove("LfxPbrSpecular");
        }
    }

    @Inject(method = "apply", at = @At("RETURN"))
    private void lumenfx$activate(CallbackInfo ci) {
        if (lumenfx$changed) GL20C.glUniform1i(lumenfx$location, lumenfx$active ? 1 : 0);
    }
}
