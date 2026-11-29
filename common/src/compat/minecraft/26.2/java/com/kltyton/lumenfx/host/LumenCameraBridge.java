package com.kltyton.lumenfx.host;

import net.minecraft.client.renderer.state.level.CameraRenderState;

/** MC 26.2+ bridge between Minecraft's CameraRenderState and cross-version LumenCameraState. */
public final class LumenCameraBridge {
    private LumenCameraBridge() { }

    public static LumenCameraState fromNative(CameraRenderState src) {
        LumenCameraState dst = new LumenCameraState();
        dst.pos = src.pos;
        dst.blockPos = src.blockPos;
        dst.xRot = src.xRot;
        dst.yRot = src.yRot;
        dst.orientation.set(src.orientation);
        dst.viewRotationMatrix.set(src.viewRotationMatrix);
        dst.projectionMatrix.set(src.projectionMatrix);
        dst.initialized = src.initialized;
        dst.depthFar = src.depthFar;
        dst.hudFov = src.hudFov;
        dst.panoramicMode = src.isPanoramicMode;
        dst.cullFrustum = src.cullFrustum;
        return dst;
    }

    public static CameraRenderState toNative(LumenCameraState src) {
        CameraRenderState dst = new CameraRenderState();
        dst.pos = src.pos;
        dst.blockPos = src.blockPos;
        dst.xRot = src.xRot;
        dst.yRot = src.yRot;
        dst.orientation.set(src.orientation);
        dst.viewRotationMatrix.set(src.viewRotationMatrix);
        dst.projectionMatrix.set(src.projectionMatrix);
        dst.initialized = src.initialized;
        dst.depthFar = src.depthFar;
        dst.hudFov = src.hudFov;
        dst.isPanoramicMode = src.panoramicMode;
        dst.cullFrustum = src.cullFrustum;
        return dst;
    }
}
