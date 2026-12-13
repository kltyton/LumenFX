package com.kltyton.lumenfx.client.event;

import com.kltyton.lumenfx.client.render.frame.FrameResourceReleaser;
import com.kltyton.lumenfx.client.render.pass.SceneDepthSnapshot;
import com.kltyton.lumenfx.common.collision.BlockSelectorFilter;
import com.kltyton.lumenfx.common.collision.VoxelWorldIndex;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;

public final class WorldFxClientEvents {
    static {
        VoxelWorldIndex.clientOwnerCheck(() -> Minecraft.getInstance().isSameThread());
        com.kltyton.lumenfx.client.keyframe.Blaze3dKeyframeAdapter.install();
    }

    private WorldFxClientEvents() {
    }

    public static void ensureInitialized() {
        com.kltyton.lumenfx.client.keyframe.Blaze3dKeyframeAdapter.install();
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
                com.kltyton.lumenfx.host.LumenMcCompat.chunkX(position),
                com.kltyton.lumenfx.host.LumenMcCompat.chunkZ(position));
    }

    public static void onClientTagsUpdated() {
        BlockSelectorFilter.tagsChanged();
    }

    public static void onLevelUnload(ClientLevel level) {
        com.kltyton.lumenfx.client.component.camera.LumenCameraShakeManager.INSTANCE.clearAll();
        com.kltyton.lumenfx.client.component.postprocess.LumenPostProcessManager.INSTANCE.clearAll();
        com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager.onLevelUnload();
        VoxelWorldIndex.levelUnloaded(level);
        SceneDepthSnapshot.release();
    }
}
