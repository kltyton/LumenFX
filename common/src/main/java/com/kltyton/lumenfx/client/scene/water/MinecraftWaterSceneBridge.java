package com.kltyton.lumenfx.client.scene.water;

import com.kltyton.lumenfx.api.client.water.NiagaraWaterScene;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/**
 * Automatically maps nearby Minecraft water fluids into a {@link NiagaraWaterScene} on demand.
 * Zero work is performed in worlds where no Niagara water DataInterface has requested a snapshot
 * unless refreshed explicitly, and external {@link NiagaraWaterWorlds#publish} calls always take precedence.
 */
public final class MinecraftWaterSceneBridge {
    public static final String COMPONENT_PATH = "minecraft:water";
    public static final String ACTOR_PATH = "minecraft:world_water";

    private static final int DEFAULT_RADIUS = 32;
    private static final int REFRESH_INTERVAL_TICKS = 10;
    private static final double MOVE_THRESHOLD_SQ = 64.0; // 8 blocks
    private static final long DEMAND_IDLE_TICKS = 100L;

    private static final class WorldState {
        volatile NiagaraWaterScene scene = NiagaraWaterScene.EMPTY;
        int lastCenterX = Integer.MIN_VALUE;
        int lastCenterZ = Integer.MIN_VALUE;
        long lastCaptureTick = Long.MIN_VALUE;
        long lastDemandTick = Long.MIN_VALUE;
        boolean dirty = true;
    }

    private static final Map<ClientLevel, WorldState> STATES = new ConcurrentHashMap<>();

    private MinecraftWaterSceneBridge() { }

    public static void markDemand(ClientLevel level) {
        WorldState state = STATES.computeIfAbsent(level, ignored -> new WorldState());
        long now = level.getGameTime();
        state.lastDemandTick = now;
        if (state.lastCaptureTick == Long.MIN_VALUE) {
            refreshNow(level, state, now);
        }
    }

    public static void tick(ClientLevel level) {
        WorldState state = STATES.get(level);
        if (state == null) return;
        long now = level.getGameTime();
        if (now - state.lastDemandTick > DEMAND_IDLE_TICKS) {
            return;
        }
        Minecraft mc = Minecraft.getInstance();
        Vec3 focus = focusPoint(mc);
        if (focus == null) return;
        double dx = focus.x - state.lastCenterX;
        double dz = focus.z - state.lastCenterZ;
        boolean moved = state.lastCenterX == Integer.MIN_VALUE || (dx * dx + dz * dz) >= MOVE_THRESHOLD_SQ;
        boolean expired = (now - state.lastCaptureTick) >= REFRESH_INTERVAL_TICKS;
        if (state.dirty || moved || expired) {
            refreshNow(level, state, now);
        }
    }

    public static void onBlockChanged(ClientLevel level, BlockPos pos) {
        WorldState state = STATES.get(level);
        if (state == null || state.lastCenterX == Integer.MIN_VALUE) return;
        if (Math.abs(pos.getX() - state.lastCenterX) <= DEFAULT_RADIUS + 2
                && Math.abs(pos.getZ() - state.lastCenterZ) <= DEFAULT_RADIUS + 2) {
            state.dirty = true;
        }
    }

    public static void onChunkChanged(ClientLevel level, ChunkPos pos) {
        WorldState state = STATES.get(level);
        if (state == null || state.lastCenterX == Integer.MIN_VALUE) return;
        int chunkCenterX = pos.getMinBlockX() + 8;
        int chunkCenterZ = pos.getMinBlockZ() + 8;
        if (Math.abs(chunkCenterX - state.lastCenterX) <= DEFAULT_RADIUS + 16
                && Math.abs(chunkCenterZ - state.lastCenterZ) <= DEFAULT_RADIUS + 16) {
            state.dirty = true;
        }
    }

    public static NiagaraWaterScene snapshot(ClientLevel level) {
        markDemand(level);
        WorldState state = STATES.get(level);
        return state == null ? NiagaraWaterScene.EMPTY : state.scene;
    }

    public static void remove(ClientLevel level) {
        STATES.remove(level);
    }

    public static void clear() {
        STATES.clear();
    }

    private static void refreshNow(ClientLevel level, WorldState state, long nowTick) {
        Minecraft mc = Minecraft.getInstance();
        if (mc == null || mc.level != level) return;
        Vec3 focus = focusPoint(mc);
        if (focus == null) return;
        int cx = (int) Math.floor(focus.x);
        int cz = (int) Math.floor(focus.z);
        float seconds = nowTick * 0.05f;
        long profStart = com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.begin();
        MinecraftWaterRegionSnapshot region = MinecraftWaterRegionSnapshot.capture(level, cx, cz, DEFAULT_RADIUS, seconds);
        if (com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.ENABLED) {
            com.kltyton.lumenfx.client.simulation.niagara.NiagaraRuntimeProfiler.recordEvent(
                    "MinecraftWaterRegionSnapshot.capture", "water_bridge",
                    "r=" + DEFAULT_RADIUS + ",hasWater=" + region.hasAnyWater(),
                    System.nanoTime() - profStart, false);
        }
        if (region.hasAnyWater()) {
            MinecraftWaterBody body = new MinecraftWaterBody(0, region);
            state.scene = new NiagaraWaterScene(
                    List.of(new NiagaraWaterScene.Body(COMPONENT_PATH, ACTOR_PATH, body)),
                    body
            );
        } else {
            state.scene = NiagaraWaterScene.EMPTY;
        }
        state.lastCenterX = cx;
        state.lastCenterZ = cz;
        state.lastCaptureTick = nowTick;
        state.dirty = false;
    }

    private static @Nullable Vec3 focusPoint(@Nullable Minecraft mc) {
        if (mc == null) return null;
        if (mc.player != null) return mc.player.position();
        var camEntity = com.kltyton.lumenfx.host.LumenMcCompat.mainCameraEntity();
        if (camEntity != null) return camEntity.position();
        return null;
    }
}
