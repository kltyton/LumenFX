package com.kltyton.lumenfx.client.render.hdr.mixin;

import com.kltyton.lumenfx.api.client.VfxCameraShakes;
import com.kltyton.lumenfx.client.component.camera.LumenCameraShakeManager;
import com.kltyton.lumenfx.client.render.hdr.WorldHdrCapture;
import net.minecraft.client.Camera;
import net.minecraft.world.phys.Vec3;
import org.joml.Vector3f;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyArg;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Invalidates scene history on camera reset and applies active camera shake offsets after camera alignment. */
@Mixin(Camera.class)
abstract class CameraCutMixin {
    @Shadow private Vec3 position;
    @Shadow private float xRot;
    @Shadow private float yRot;
    @Unique private float lumenfx$shakeRollRadians;
    @Shadow @Final private Vector3f forwards;
    @Shadow @Final private Vector3f up;
    @Shadow @Final private Vector3f left;

    @Shadow protected abstract void setRotation(float yRot, float xRot);
    @Shadow protected abstract void setPosition(Vec3 pos);

    @Inject(method = "reset", at = @At("HEAD"))
    private void lumenfx$cameraCut(CallbackInfo callback) {
        WorldHdrCapture.INSTANCE.cameraCut();
        LumenCameraShakeManager.INSTANCE.clearLastPose();
    }

    @Inject(method = "alignWithEntity(F)V", at = @At("TAIL"))
    private void lumenfx$applyCameraShake(float partialTick, CallbackInfo callback) {
        VfxCameraShakes.CameraPoseSnapshot snapshot = LumenCameraShakeManager.INSTANCE.evaluateCameraPose(
                this.position,
                this.yRot,
                this.xRot,
                0.0f,
                this.forwards,
                this.up,
                this.left);
        if (!snapshot.deltaPositionBlocks().equals(Vec3.ZERO)) {
            this.setPosition(snapshot.appliedPosition());
        }
        if (snapshot.deltaYaw() != 0.0f || snapshot.deltaPitch() != 0.0f || snapshot.deltaRoll() != 0.0f) {
            this.lumenfx$shakeRollRadians = (float) Math.toRadians(-snapshot.deltaRoll());
            try {
                this.setRotation(snapshot.appliedYaw(), snapshot.appliedPitch());
            } finally {
                this.lumenfx$shakeRollRadians = 0.0f;
            }
        }
    }

    // Vanilla rebuilds all three camera axes and invalidates the view matrix in setRotation.
    // Compose the shake with the angle passed to its quaternion before those updates.
    @ModifyArg(method = "setRotation(FF)V", at = @At(value = "INVOKE",
            target = "Lorg/joml/Quaternionf;rotationYXZ(FFF)Lorg/joml/Quaternionf;"), index = 2)
    private float lumenfx$composeShakeRoll(float angle) {
        return angle + this.lumenfx$shakeRollRadians;
    }
}
