package com.kltyton.lumenfx.common.collision;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.ChunkPos;
import com.kltyton.lumenfx.host.LumenServerCompat;

/** Maintains server collision caches over chunk replacement and level shutdown. */
public final class ServerCollisionWorldEvents {

    public static void onChunkChanged(ServerLevel level, ChunkPos position) {
        VoxelWorldIndex.chunkChanged(level, LumenServerCompat.chunkX(position), LumenServerCompat.chunkZ(position));
    }

    public static void onLevelUnload(ServerLevel level) {
        VoxelWorldIndex.levelUnloaded(level);
    }
}
