package com.kltyton.lumenfx.common.collision;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;

/** Maintains server collision caches over chunk replacement and level shutdown. */
public final class ServerCollisionWorldEvents {
    private ServerCollisionWorldEvents() { }

    public static void onChunkChanged(ServerLevel level, ChunkPos position) {
        VoxelWorldIndex.chunkChanged(level, com.kltyton.lumenfx.host.LumenServerCompat.chunkX(position), com.kltyton.lumenfx.host.LumenServerCompat.chunkZ(position));
    }

    public static void onLevelUnload(ServerLevel level) {
        VoxelWorldIndex.levelUnloaded(level);
    }
}
