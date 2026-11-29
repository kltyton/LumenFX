package com.kltyton.lumenfx.client.render.light.shadow;

import com.kltyton.lumenfx.gpu.pipeline.LumenProjectionType;
import com.kltyton.lumenfx.host.LumenCameraState;
import net.minecraft.world.phys.Vec3;
import org.joml.Matrix4fc;

/** Matrices used by source-space terrain and host-space feature submissions to the same depth views. */
public interface ShadowRasterViews {
    Matrix4fc raster(int index);
    Matrix4fc hostView(int index);
    Matrix4fc hostProjection(int index);
    LumenCameraState camera(int index, Vec3 origin);
    LumenProjectionType projectionType();
}
