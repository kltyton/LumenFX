package com.kltyton.lumenfx.host;

import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.jspecify.annotations.Nullable;

/** Cross-version camera snapshot replacing MC 26.2+ CameraRenderState in shared engine code. */
public final class LumenCameraState {
    public Vec3 pos = Vec3.ZERO;
    public BlockPos blockPos = BlockPos.ZERO;
    public float xRot;
    public float yRot;
    public final Quaternionf orientation = new Quaternionf();
    public final Matrix4f viewRotationMatrix = new Matrix4f();
    public final Matrix4f projectionMatrix = new Matrix4f();
    public boolean initialized;
    public float depthFar;
    public float hudFov = 70.0f;
    public boolean firstPerson;
    public boolean panoramicMode;
    public @Nullable Frustum cullFrustum;
}
