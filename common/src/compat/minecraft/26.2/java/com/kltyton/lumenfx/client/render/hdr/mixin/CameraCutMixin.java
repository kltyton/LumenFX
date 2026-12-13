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
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/** Invalidates scene history on camera reset and applies active camera shake offsets after camera alignment. */
@Mixin(Camera.class)
abstract class CameraCutMixin {
    @Shadow private Vec3 position;
    @Shadow private float xRot;
    @Shadow private float yRot;
    @Shadow private float roll;
    @Shadow @Final private Vector3f forwards;
    @Shadow @Final private Vector3f up;
    @Shadow @Final private Vector3f left;

    @Shadow protected abstract void setRotation(float yRot, float xRot, float roll);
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
                this.roll,
                this.forwards,
                this.up,
                this.left);
        if (!snapshot.deltaPositionBlocks().equals(Vec3.ZERO)) {
            this.setPosition(snapshot.appliedPosition());
        }
        if (snapshot.deltaYaw() != 0.0f || snapshot.deltaPitch() != 0.0f || snapshot.deltaRoll() != 0.0f) {
            this.setRotation(snapshot.appliedYaw(), snapshot.appliedPitch(), snapshot.appliedRoll());
        }
    }
}
