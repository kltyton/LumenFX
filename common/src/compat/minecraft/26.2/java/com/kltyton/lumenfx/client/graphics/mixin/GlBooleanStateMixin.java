package com.kltyton.lumenfx.client.graphics.mixin;

import com.kltyton.lumenfx.client.graphics.GlBooleanStateAccess;
import com.kltyton.lumenfx.client.graphics.GlIndexedBlendState;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.lwjgl.opengl.GL33C;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Redirects {@code GL_BLEND} toggles in MC 26.2's {@code GlStateManager$BooleanState} through
 * {@link GlIndexedBlendState} so per-attachment MRT blend changes use {@code glEnablei}/{@code glDisablei}
 * instead of clobbering all draw buffers via global {@code glEnable}/{@code glDisable}.
 */
@Mixin(targets = "com.mojang.blaze3d.opengl.GlStateManager$BooleanState")
abstract class GlBooleanStateMixin implements GlBooleanStateAccess {
    @Shadow @Final private int state;
    @Shadow private boolean enabled;

    @Inject(method = "<init>(I)V", at = @At("RETURN"))
    private void lumenfx$registerBlendState(int state, CallbackInfo ci) {
        if (state == GL33C.GL_BLEND) {
            GlIndexedBlendState.INSTANCE.registerBlendBooleanState(this);
        }
    }

    @WrapOperation(method = "setEnabled(Z)V", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL33C;glEnable(I)V"))
    private void lumenfx$indexedBlendEnable(int capability, Operation<Void> original) {
        if (capability == GL33C.GL_BLEND) {
            GlIndexedBlendState.INSTANCE.onBooleanStateGlToggle(true);
            return;
        }
        original.call(capability);
    }

    @WrapOperation(method = "setEnabled(Z)V", at = @At(value = "INVOKE",
            target = "Lorg/lwjgl/opengl/GL33C;glDisable(I)V"))
    private void lumenfx$indexedBlendDisable(int capability, Operation<Void> original) {
        if (capability == GL33C.GL_BLEND) {
            GlIndexedBlendState.INSTANCE.onBooleanStateGlToggle(false);
            return;
        }
        original.call(capability);
    }

    @Override
    public boolean lumenfx$isEnabled() {
        return this.enabled;
    }

    @Override
    public void lumenfx$syncEnabledWithoutGl(boolean enabled) {
        this.enabled = enabled;
    }
}
