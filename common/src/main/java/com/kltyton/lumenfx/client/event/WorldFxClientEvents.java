package com.kltyton.lumenfx.client.event;

import com.kltyton.lumenfx.client.render.gpu.LumenFramePipeline;
import com.kltyton.lumenfx.client.render.gpu.LumenGpuTexturePool;
import com.kltyton.lumenfx.effect.simulation.unity.UnityParticleContacts;
import com.kltyton.lumenfx.effect.simulation.world.LumenWorldBlockCache;
import com.kltyton.lumenfx.host.LumenMcCompat;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;

import com.kltyton.lumenfx.client.component.camera.LumenCameraShakeManager;
import com.kltyton.lumenfx.client.component.postprocess.LumenPostProcessManager;
import com.kltyton.lumenfx.client.keyframe.Blaze3dKeyframeAdapter;
import com.kltyton.lumenfx.client.keyframe.KeyframeEffectManager;
public final class WorldFxClientEvents {
    static {
        Blaze3dKeyframeAdapter.install();
    }

    public static void ensureInitialized() {
        Blaze3dKeyframeAdapter.install();
    }

    public static void onFrameStart() {
        // Reserved for per-frame client VFX lifecycle hooks.
    }

    public static void onFrameEnd() {
        LumenGpuTexturePool.resetFrameDepth();
        LumenFramePipeline.flushDeferredReleases();
    }

    public static void onChunkChanged(ClientLevel level, ChunkPos position) {
        LumenWorldBlockCache.invalidateChunk(level, LumenMcCompat.chunkX(position), LumenMcCompat.chunkZ(position));
    }

    public static void onClientTagsUpdated() {
        UnityParticleContacts.notifyBlockTagsReloaded();
    }

    public static void onLevelUnload(ClientLevel level) {
        LumenWorldBlockCache.evictLevel(level);
        LumenCameraShakeManager.INSTANCE.clearAll();
        LumenPostProcessManager.INSTANCE.clearAll();
        KeyframeEffectManager.onLevelUnload();
        LumenGpuTexturePool.disposeSceneDepth();
    }
}
