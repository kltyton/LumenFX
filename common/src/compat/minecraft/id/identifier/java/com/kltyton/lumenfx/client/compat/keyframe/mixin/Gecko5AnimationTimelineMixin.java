package com.kltyton.lumenfx.client.compat.keyframe.mixin;

import com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;

/**
 * GeckoLib exposes no dispatch scope shared by a particle callback and KBR's automatic hook.
 * Wrap only that invocation so other wrappers run and exceptions always unwind the token.
 * Modern Mixin emits a list for Redirect.at which older MixinExtras on 26.2 cannot read.
 */
@Pseudo
@Mixin(targets = "com.geckolib.animation.state.AnimationTimeline", remap = false)
public abstract class Gecko5AnimationTimelineMixin {
    @WrapOperation(
            method = "triggerKeyframeMarkersBetween",
            at = @At(
                    value = "INVOKE",
                    target = "Lcom/geckolib/animation/AnimationController$KeyframeEventHandler;handle(Lcom/geckolib/animation/state/KeyFrameEvent;)V",
                    ordinal = 1
            ),
            remap = false
    )
    private void lumenfx$dispatchParticleKeyframe(@Coerce Object handler, @Coerce Object event,
                                                  Operation<Void> original) {
        Object token = KeyframeEffectManager.enterDispatchScope(this);
        try {
            original.call(handler, event);
        } finally {
            KeyframeEffectManager.exitDispatchScope(token);
        }
    }
}
