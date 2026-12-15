package com.kltyton.lumenfx.client.platform;

import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.graphics.RenderPearlCompat;
import com.kltyton.lumenfx.client.render.motion.OwnerKey;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.fabricmc.fabric.api.client.rendering.v1.RenderStateDataKey;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import org.jspecify.annotations.Nullable;

final class LumenClientPlatformImpl {
    private static final RenderStateDataKey<VfxEngine.FrameInput> FRAME =
            RenderStateDataKey.create(() -> "lumenfx:effect_frame");
    private static final RenderStateDataKey<OwnerKey> MOTION_OWNER =
            RenderStateDataKey.create(() -> "lumenfx:motion_owner");

    static VfxEngine.@Nullable FrameInput getFrameInput(LevelRenderState state) {
        return state.getData(FRAME);
    }

    static void setFrameInput(LevelRenderState state, VfxEngine.FrameInput input) {
        state.setData(FRAME, input);
    }

    static @Nullable OwnerKey getMotionOwner(EntityRenderState state) {
        return state.getData(MOTION_OWNER);
    }

    static void setMotionOwner(EntityRenderState state, OwnerKey owner) {
        state.setData(MOTION_OWNER, owner);
    }

    static RenderPipeline.Builder toBuilder(RenderPipeline pipeline) {
        return RenderPearlCompat.toBuilder(pipeline);
    }
}
