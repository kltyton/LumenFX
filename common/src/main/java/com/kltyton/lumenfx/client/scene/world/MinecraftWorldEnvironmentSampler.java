package com.kltyton.lumenfx.client.scene.world;

import com.kltyton.lumenfx.client.scene.world.MinecraftWorldGeometryCache.FluidKind;
import com.kltyton.lumenfx.client.scene.world.MinecraftWorldGeometryCache.SurfaceMaterial;
import java.util.Objects;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * Unified world environment sampler exposing Minecraft block/sky light (L43), fluid type and flow
 * (L41), biome temperature and live weather state (L42), and cached ground surface material (L40).
 */
public final class MinecraftWorldEnvironmentSampler {
    public record Sample(
            int blockLight,
            int skyLight,
            float normalizedBrightness,
            FluidKind fluid,
            Vec3 fluidFlow,
            float biomeTemperature,
            float rainLevel,
            float thunderLevel,
            SurfaceMaterial blockMaterial,
            SurfaceMaterial groundMaterial
    ) {
        public boolean isSubmerged() { return fluid != FluidKind.NONE; }
        public boolean isRaining() { return rainLevel > 0.05f; }
        public boolean isThundering() { return thunderLevel > 0.05f; }
    }

    private MinecraftWorldEnvironmentSampler() { }

    /** Samples lighting, fluid, weather, biome temperature, and surface materials at {@code position}. */
    public static Sample sample(Level level, Vec3 position) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(position, "position");
        BlockPos pos = BlockPos.containing(position.x, position.y, position.z);
        int blockLight = Math.max(0, Math.min(15, level.getBrightness(LightLayer.BLOCK, pos)));
        int skyLight = Math.max(0, Math.min(15, level.getBrightness(LightLayer.SKY, pos)));
        float brightness = Math.max(blockLight, skyLight) / 15.0f;

        var cell = MinecraftWorldGeometryCache.INSTANCE.queryBlock(level, pos);
        var belowCell = MinecraftWorldGeometryCache.INSTANCE.queryBlock(level, pos.below());
        Vec3 flow = Vec3.ZERO;
        if (cell.isFluid()) {
            FluidState fluidState = level.getFluidState(pos);
            if (!fluidState.isEmpty()) {
                flow = fluidState.getFlow(level, pos);
            }
        }
        float temperature = level.getBiome(pos).value().getBaseTemperature();
        float rain = level.getRainLevel(1.0f);
        float thunder = level.getThunderLevel(1.0f);
        return new Sample(
                blockLight,
                skyLight,
                brightness,
                cell.fluid(),
                flow,
                temperature,
                rain,
                thunder,
                cell.material(),
                belowCell.material()
        );
    }
}
