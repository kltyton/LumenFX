package com.kltyton.lumenfx.client.event;

import com.kltyton.lumenfx.client.render.frame.FrameResourceReleaser;
import com.kltyton.lumenfx.client.render.pass.SceneDepthSnapshot;
import com.kltyton.lumenfx.common.collision.BlockSelectorFilter;
import com.kltyton.lumenfx.common.collision.VoxelWorldIndex;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;

import com.kltyton.lumenfx.client.component.camera.LumenCameraShakeManager;
import com.kltyton.lumenfx.client.component.postprocess.LumenPostProcessManager;
import com.kltyton.lumenfx.client.keyframe.Blaze3dKeyframeAdapter;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager;
import com.kltyton.lumenfx.host.LumenMcCompat;
public final class WorldFxClientEvents {
    static {
        VoxelWorldIndex.clientOwnerCheck(() -> Minecraft.getInstance().isSameThread());
        Blaze3dKeyframeAdapter.install();
    }

    public static void ensureInitialized() {
        Blaze3dKeyframeAdapter.install();
    }

    public static void onFrameStart() {
        // Reserved for per-frame client VFX lifecycle hooks.
    }

    public static void onFrameEnd() {
        SceneDepthSnapshot.endFrame();
        FrameResourceReleaser.endFrame();
    }

    public static void onChunkChanged(ClientLevel level, ChunkPos position) {
        VoxelWorldIndex.chunkChanged(level,
                LumenMcCompat.chunkX(position),
                LumenMcCompat.chunkZ(position));
    }

    public static void onClientTagsUpdated() {
        BlockSelectorFilter.tagsChanged();
    }

    public static void onLevelUnload(ClientLevel level) {
        LumenCameraShakeManager.INSTANCE.clearAll();
        LumenPostProcessManager.INSTANCE.clearAll();
        KeyframeEffectManager.onLevelUnload();
        VoxelWorldIndex.levelUnloaded(level);
        SceneDepthSnapshot.release();
    }
}
