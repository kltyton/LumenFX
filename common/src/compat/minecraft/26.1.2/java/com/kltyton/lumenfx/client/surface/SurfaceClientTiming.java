package com.kltyton.lumenfx.client.surface;

import net.minecraft.client.Minecraft;

/** Partial tick adapter for the 26.1.2 delta tracker API. */
public final class SurfaceClientTiming {
    private SurfaceClientTiming() { }
    public static float partialTick(Minecraft minecraft) {
        return minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
    }
}
