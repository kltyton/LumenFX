package com.kltyton.lumenfx.client.surface;

import net.minecraft.client.Minecraft;

/** Partial tick adapter for the legacy frame-time API shared by 1.20.1 and 1.21.1. */
public final class SurfaceClientTiming {
    private SurfaceClientTiming() { }
    public static float partialTick(Minecraft minecraft) { return minecraft.getFrameTime(); }
}
