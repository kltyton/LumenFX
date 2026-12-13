package com.kltyton.lumenfx.client.surface.state;

import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.Association;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.SlotKey;
import com.kltyton.lumenfx.api.client.surface.EntitySurfaceOverlays;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/** Keeps immutable lookup keys for an observed entity while reading live material parameters. */
final class EntitySurfaceParameterOverrides {
    private final Keys uuid;
    private @Nullable Keys entityKeys;
    @Nullable Float wetness;
    @Nullable Float rain;
    @Nullable Float activity;
    @Nullable Float sheen;
    @Nullable Float frost;

    EntitySurfaceParameterOverrides(Entity entity) {
        uuid = new Keys(entity.getUUID());
    }

    void read(Entity entity) {
        if (read(uuid)) return;
        if (entityKeys == null || entityKeys.wetness.targetKey() != entity) {
            entityKeys = new Keys(entity);
        }
        read(entityKeys);
    }

    private boolean read(Keys keys) {
        wetness = MaterialSlotParameters.getScalar(keys.wetness);
        rain = MaterialSlotParameters.getScalar(keys.rain);
        activity = MaterialSlotParameters.getScalar(keys.activity);
        sheen = MaterialSlotParameters.getScalar(keys.sheen);
        frost = MaterialSlotParameters.getScalar(keys.frost);
        return wetness != null || rain != null || activity != null || sheen != null || frost != null;
    }

    private record Keys(SlotKey wetness, SlotKey rain, SlotKey activity, SlotKey sheen, SlotKey frost) {
        Keys(Object target) {
            this(key(target, EntitySurfaceOverlays.PARAM_WETNESS), key(target, EntitySurfaceOverlays.PARAM_RAIN_EXPOSURE),
                    key(target, EntitySurfaceOverlays.PARAM_DROPLET_ACTIVITY), key(target, EntitySurfaceOverlays.PARAM_SHEEN_BOOST),
                    key(target, EntitySurfaceOverlays.PARAM_FROST));
        }

        private static SlotKey key(Object target, String name) {
            return new SlotKey(target, 0, 0, Association.GLOBAL, name);
        }
    }
}
