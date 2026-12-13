package com.kltyton.lumenfx.client.surface;

import net.minecraft.client.Minecraft;

/** Fraction of the current game tick used by the 1.21.1 entity renderer. */
public final class SurfaceClientTiming {
    private SurfaceClientTiming() { }
    public static float partialTick(Minecraft minecraft) {
        return minecraft.getTimer().getGameTimeDeltaPartialTick(false);
    }
}
