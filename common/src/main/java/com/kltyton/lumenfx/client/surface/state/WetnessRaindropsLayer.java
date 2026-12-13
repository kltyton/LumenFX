package com.kltyton.lumenfx.client.surface.state;

import com.kltyton.lumenfx.LumenFx;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceLayer;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceProfile;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceState;
import net.minecraft.resources.Identifier;

/**
 * Built-in primary dynamic PBR surface layer driving physically-based wetness, porous absorption
 * darkening, glossy water-film clearcoat modulation, and gravity-sliding raindrop relief.
 */
public final class WetnessRaindropsLayer implements EntitySurfaceLayer {
    public static final Identifier ID = LumenFx.id("wetness_raindrops");
    public static final WetnessRaindropsLayer INSTANCE = new WetnessRaindropsLayer();

    private WetnessRaindropsLayer() { }

    @Override
    public Identifier id() {
        return ID;
    }

    @Override
    public int order() {
        return 10;
    }

    @Override
    public boolean isActive(EntitySurfaceProfile profile, EntitySurfaceState state) {
        if (!profile.wetnessEnabled()) {
            return state.sheenBoost() > EntitySurfaceState.ACTIVE_EPSILON
                    || state.frostLevel() > EntitySurfaceState.ACTIVE_EPSILON;
        }
        return state.isDynamicActive();
    }

    @Override
    public void populateUniforms(EntitySurfaceProfile profile, EntitySurfaceState state, UniformSink sink) {
        if (profile.wetnessEnabled()) {
            sink.wetness = Math.max(sink.wetness, state.wetness());
            sink.rainExposure = Math.max(sink.rainExposure, state.rainExposure());
            sink.submersion = Math.max(sink.submersion, state.submersion());
            sink.dropletActivity = Math.max(sink.dropletActivity, state.dropletActivity());
        }
        sink.sheenBoost = Math.max(sink.sheenBoost, state.sheenBoost());
        sink.frostLevel = Math.max(sink.frostLevel, state.frostLevel());
    }
}
