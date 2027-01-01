package com.kltyton.lumenfx.examples.surface;

import com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceStateProvider;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/** Single client-thread provider for both examples. Update once per simulation tick, never per draw. */
public final class SurfaceRig implements EntitySurfaceStateProvider, AutoCloseable {
    private static final float DT = 1f / 20f;
    private static final float FULL_SUPPLY = .45f;
    private final Map<UUID, Track> tracks = new HashMap<>();
    private boolean closed;

    private SurfaceRig() {}

    public static SurfaceRig attach() {
        var rig = new SurfaceRig();
        EntitySurfaceOverlays.registerStateProvider(rig);
        return rig;
    }

    /** Example 30. A cold spell deposits frost. Heat turns that deposit into mobile meltwater. */
    public void frostTick(UUID id, float degreesC) {
        advance(id, degreesC, 0);
    }

    /** Example 31. Supply is local, already accounting for shelter. A value of zero lets the coat dry. */
    public void rainTick(UUID id, float exposure) {
        advance(id, 16, exposure);
    }

    /** Sample vanilla rain at the top of the bounding box, without requesting unloaded chunks. */
    public void rainTick(Entity entity) {
        var level = entity.level();
        var top = BlockPos.containing(entity.getX(), entity.getBoundingBox().maxY, entity.getZ());
        var chunk = level.getChunkSource().getChunk(top.getX() >> 4, top.getZ() >> 4, ChunkStatus.FULL, false);
        boolean exposed = chunk != null && level.isRainingAt(top);
        rainTick(entity.getUUID(), exposed ? clamp(level.getRainLevel(1)) : 0);
    }

    private void advance(UUID id, float degreesC, float supply) {
        if (closed) throw new IllegalStateException("Detached surface rig");
        Objects.requireNonNull(id, "entity");
        if (!Float.isFinite(degreesC) || !Float.isFinite(supply) || supply < 0 || supply > 1) {
            throw new IllegalArgumentException("Expected finite temperature and exposure in [0,1]");
        }
        Track track = tracks.get(id);
        if (track == null) {
            if (degreesC >= 0 && supply == 0) return;
            track = new Track();
            tracks.put(id, track);
        }
        track.previous = track.now;
        var prev = track.previous;
        float cold = clamp(-degreesC / 12);
        float heat = clamp(degreesC / 12);
        float melt = Math.min(prev.ice, heat * DT * .31f);
        float freeze = Math.min(prev.water, Math.min(1 - prev.ice, cold * DT * .33f));
        float ice = clamp(prev.ice - melt + freeze + cold * DT * .22f);
        float evaporation = (.023f + .053f * heat) * (1 - supply) * DT;
        float water = clamp(prev.water + melt - freeze + supply * DT * FULL_SUPPLY - evaporation);
        // Both sources must be expressed as fractions of the same maximum inflow.
        float inflow = Math.max(supply, melt / (DT * FULL_SUPPLY));
        float activity = Math.min(clamp(water * 2), Math.max(inflow, prev.activity - DT * .43f));
        // Keep the time phase of residual beads fixed after supply and melt have stopped.
        float seconds = prev.seconds + (melt > 0 || supply > 0 ? DT : 0);
        track.now = new Film(ice, water, supply, activity, seconds);
        if (track.now.dry() && prev.dry()) tracks.remove(id);
    }

    @Override
    public EntitySurfaceState sample(Entity entity, float partialTick, EntitySurfaceState current) {
        return evaluate(entity.getUUID(), partialTick, current);
    }

    EntitySurfaceState evaluate(UUID id, float partialTick, EntitySurfaceState current) {
        var track = tracks.get(id);
        if (track == null) return current;
        var a = track.previous;
        var b = track.now;
        float t = clamp(partialTick);
        float water = mix(a.water, b.water, t);
        float ice = mix(a.ice, b.ice, t);
        if (water == 0 && ice == 0) return current;
        // An existing animated overlay keeps ownership of its animation clock.
        float clock = current.requiresContinuousAnimation() ? current.timeSeconds() : mix(a.seconds, b.seconds, t);
        return new EntitySurfaceState(
                Math.max(water, current.wetness()), Math.max(mix(a.supply, b.supply, t), current.rainExposure()),
                current.submersion(), Math.max(mix(a.activity, b.activity, t), current.dropletActivity()),
                current.sheenBoost(), Math.max(ice, current.frostLevel()), clock, current.entitySeed(),
                current.distanceToCameraSq(), current.soakedHeight(), Math.max(water, current.rainWetness()));
    }

    public void remove(UUID id) { tracks.remove(id); }

    @Override
    public void close() {
        if (!closed) {
            closed = true;
            EntitySurfaceOverlays.unregisterStateProvider(this);
            tracks.clear();
        }
    }

    private record Film(float ice, float water, float supply, float activity, float seconds) {
        boolean dry() { return ice == 0 && water == 0; }
    }

    private static final class Track {
        Film now = new Film(0, 0, 0, 0, 0);
        Film previous = now;
    }

    private static float clamp(float x) { return Math.min(1f, Math.max(0f, x)); }
    private static float mix(float a, float b, float t) { return a + (b - a) * t; }
}
