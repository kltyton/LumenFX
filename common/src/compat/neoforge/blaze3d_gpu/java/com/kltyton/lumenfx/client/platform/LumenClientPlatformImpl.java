package com.kltyton.lumenfx.client.platform;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.client.VfxEngine;
import com.kltyton.lumenfx.client.render.motion.OwnerKey;
import com.mojang.blaze3d.pipeline.RenderPipeline;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.util.context.ContextKey;
import org.jspecify.annotations.Nullable;

final class LumenClientPlatformImpl {
    private static final ContextKey<VfxEngine.FrameInput> FRAME = new ContextKey<>(LumenFx.id("effect_frame"));
    private static final ContextKey<OwnerKey> MOTION_OWNER = new ContextKey<>(LumenFx.id("motion_owner"));

    static VfxEngine.@Nullable FrameInput getFrameInput(LevelRenderState state) {
        return state.getRenderData(FRAME);
    }

    static void setFrameInput(LevelRenderState state, VfxEngine.FrameInput input) {
        state.setRenderData(FRAME, input);
    }

    static @Nullable OwnerKey getMotionOwner(EntityRenderState state) {
        return state.getRenderData(MOTION_OWNER);
    }

    static void setMotionOwner(EntityRenderState state, OwnerKey owner) {
        state.setRenderData(MOTION_OWNER, owner);
    }

    static RenderPipeline.Builder toBuilder(RenderPipeline pipeline) {
        return pipeline.toBuilder();
    }
}
