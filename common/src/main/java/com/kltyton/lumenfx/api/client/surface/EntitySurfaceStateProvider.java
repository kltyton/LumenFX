package com.kltyton.lumenfx.api.client.surface;

import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/**
 * Optional SPI allowing external mods to supply or modulate per-entity dynamic PBR surface state
 * (for example spell-driven soaking, oil coating, frost buildup, or custom character sheen states).
 */
@FunctionalInterface
public interface EntitySurfaceStateProvider {
    /**
     * Evaluates or modifies the dynamic surface state for {@code entity}.
     *
     * @param entity the live client entity
     * @param partialTick current frame partial tick
     * @param current the state computed by earlier providers (including any installed water simulation)
     * @return an updated {@link EntitySurfaceState}, or {@code null} to leave {@code current} unchanged
     */
    @Nullable EntitySurfaceState sample(Entity entity, float partialTick, EntitySurfaceState current);
}
