package com.kltyton.lumenfx.client.resource;

import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.parameter.NiagaraCollisionWorld;
import com.kltyton.lumenfx.client.simulation.niagara.interfaces.MinecraftNiagaraCollisionWorld;
import com.kltyton.lumenfx.host.LumenMcCompat;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.HitResult;

/** Local pack declarations for the dry run only. Channel numbers are project-specific. */
public record PrewarmCollisionProfile(Map<Integer, Query> channels) {
    public enum Query {
        TERRAIN, TERRAIN_WATER, VISUAL, VISUAL_WATER;

        public ClipContext.Block shape(boolean complex) {
            if (this == VISUAL || this == VISUAL_WATER) return ClipContext.Block.VISUAL;
            return complex ? ClipContext.Block.OUTLINE : ClipContext.Block.COLLIDER;
        }

        public ClipContext.Fluid fluid() {
            return this == TERRAIN_WATER || this == VISUAL_WATER
                    ? ClipContext.Fluid.WATER : ClipContext.Fluid.NONE;
        }
    }

    public PrewarmCollisionProfile {
        channels = Map.copyOf(channels);
    }

    static Map<Identifier, PrewarmCollisionProfile> parse(String namespace, JsonObject root) {
        var profiles = new LinkedHashMap<Identifier, PrewarmCollisionProfile>();
        if (!root.has("collision_queries")) return profiles;
        for (var element : root.getAsJsonArray("collision_queries")) {
            var group = element.getAsJsonObject();
            var channels = new LinkedHashMap<Integer, Query>();
            for (var entry : group.getAsJsonObject("channels").entrySet()) {
                int channel = Integer.parseInt(entry.getKey());
                if (channel < 0 || channel >= 32) throw new IllegalArgumentException("Invalid source channel " + channel);
                channels.put(channel, Query.valueOf(entry.getValue().getAsString()));
            }
            var profile = new PrewarmCollisionProfile(channels);
            for (var id : group.getAsJsonArray("effects")) {
                var effect = PrewarmPriorityRegistry.parseScopedIdentifier(namespace, id.getAsString());
                if (effect == null || !namespace.equals(effect.getNamespace()))
                    throw new IllegalArgumentException("Collision mapping outside declaring namespace: " + id);
                profiles.put(effect, profile);
            }
        }
        return profiles;
    }

    public NiagaraCollisionWorld bind(ClientLevel level) {
        var fallback = new MinecraftNiagaraCollisionWorld(level);
        return (start, end, channel, complex) -> {
            var query = channels.get(channel);
            if (query == null) return fallback.trace(start, end, channel, complex);
            var hit = level.clip(LumenMcCompat.emptyClipContext(start, end, query.shape(complex), query.fluid()));
            if (hit.getType() != HitResult.Type.BLOCK) return null;
            return MinecraftNiagaraCollisionWorld.hit(hit);
        };
    }
}
