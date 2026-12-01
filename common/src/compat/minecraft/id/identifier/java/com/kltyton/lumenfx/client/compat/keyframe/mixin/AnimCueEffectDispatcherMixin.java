package com.kltyton.lumenfx.client.compat.keyframe.mixin;

import com.kltyton.lumenfx.client.keyframe.AnimCueKeyframeBridge;
import java.util.function.BooleanSupplier;
import java.util.function.Function;
import java.util.function.Supplier;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Captures active AnimCue {@code SceneHandle} and {@code SceneDefinition} around {@code SceneEffectDispatcher.dispatch}. */
@Pseudo
@Mixin(targets = "com.kltyton.interactiveanimation.scene.playback.SceneEffectDispatcher", remap = false)
public abstract class AnimCueEffectDispatcherMixin {
    private static final String DISPATCH_13 =
            "dispatch(Lnet/minecraft/world/level/Level;"
                    + "Lcom/kltyton/interactiveanimation/api/SceneHandle;"
                    + "Lcom/kltyton/interactiveanimation/scene/asset/SceneDefinition;"
                    + "Lcom/kltyton/interactiveanimation/api/PlaybackOptions;"
                    + "ZDLjava/util/function/Supplier;"
                    + "Lnet/minecraft/world/entity/Entity;"
                    + "Ljava/util/function/Function;"
                    + "Ljava/util/function/Function;"
                    + "Ljava/util/function/BooleanSupplier;"
                    + "Lcom/kltyton/interactiveanimation/api/molang/MolangVariableStore;"
                    + "Lcom/kltyton/interactiveanimation/scene/event/AuthoritativeEventLedger;)V";

    private static final String DISPATCH_11 =
            "dispatch(Lnet/minecraft/world/level/Level;"
                    + "Lcom/kltyton/interactiveanimation/api/SceneHandle;"
                    + "Lcom/kltyton/interactiveanimation/scene/asset/SceneDefinition;"
                    + "Lcom/kltyton/interactiveanimation/api/PlaybackOptions;"
                    + "ZDLjava/util/function/Supplier;"
                    + "Lnet/minecraft/world/entity/Entity;"
                    + "Ljava/util/function/Function;"
                    + "Ljava/util/function/Function;"
                    + "Ljava/util/function/BooleanSupplier;)V";

    @Inject(method = DISPATCH_13, at = @At("HEAD"), require = 0, remap = false)
    private void lumenfx$enterDispatch13(
            Level level, @Coerce Object handle, @Coerce Object definition, @Coerce Object options,
            boolean nativePlayback, double seconds, Supplier<Vec3> primaryPos, Entity primaryEntity,
            Function<String, Vec3> rolePos, Function<String, Entity> roleEntity,
            BooleanSupplier closed, @Coerce Object variables, @Coerce Object ledger, CallbackInfo ci) {
        AnimCueKeyframeBridge.enterDispatcher(this, handle, definition);
    }

    @Inject(method = DISPATCH_13, at = @At("RETURN"), require = 0, remap = false)
    private void lumenfx$exitDispatch13(CallbackInfo ci) {
        AnimCueKeyframeBridge.exitDispatcher(this);
    }

    @Inject(method = DISPATCH_11, at = @At("HEAD"), require = 0, remap = false)
    private void lumenfx$enterDispatch11(
            Level level, @Coerce Object handle, @Coerce Object definition, @Coerce Object options,
            boolean nativePlayback, double seconds, Supplier<Vec3> primaryPos, Entity primaryEntity,
            Function<String, Vec3> rolePos, Function<String, Entity> roleEntity,
            BooleanSupplier closed, CallbackInfo ci) {
        AnimCueKeyframeBridge.enterDispatcher(this, handle, definition);
    }

    @Inject(method = DISPATCH_11, at = @At("RETURN"), require = 0, remap = false)
    private void lumenfx$exitDispatch11(CallbackInfo ci) {
        AnimCueKeyframeBridge.exitDispatcher(this);
    }
}
