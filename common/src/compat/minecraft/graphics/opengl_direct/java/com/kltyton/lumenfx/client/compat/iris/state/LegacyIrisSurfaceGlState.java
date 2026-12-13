package com.kltyton.lumenfx.client.compat.iris.state;

import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL13C;
import org.lwjgl.opengl.GL33C;

/** Small CPU-side mirror of texture state touched by GlStateManager and Iris sampler binds. */
public final class LegacyIrisSurfaceGlState {
    private static final int[] TEXTURES = new int[128];
    private static final int[] SAMPLERS = new int[128];
    private static int activeTexture = GL13C.GL_TEXTURE0;
    private LegacyIrisSurfaceGlState() { }

    public static void recordTexture(int unit, int id) { if (unit >= 0 && unit < TEXTURES.length) TEXTURES[unit] = id; }
    public static void recordSampler(int unit, int id) { if (unit >= 0 && unit < SAMPLERS.length) SAMPLERS[unit] = id; }
    public static int boundTexture(int unit) { return unit >= 0 && unit < TEXTURES.length ? TEXTURES[unit] : 0; }
    public static int boundSampler(int unit) { return unit >= 0 && unit < SAMPLERS.length ? SAMPLERS[unit] : 0; }
    public static void recordActiveTexture(int texture) { activeTexture = texture; }
    public static int activeTexture() { return activeTexture; }
    public static void restoreActiveTexture(int texture) { GL13C.glActiveTexture(texture); recordActiveTexture(texture); }

    public static void bindTexture(int unit, int id) {
        int previous = activeTexture();
        GL13C.glActiveTexture(GL13C.GL_TEXTURE0 + unit);
        GL11C.glBindTexture(GL11C.GL_TEXTURE_2D, id);
        recordTexture(unit, id);
        restoreActiveTexture(previous);
    }

    public static void bindSampler(int unit, int id) {
        GL33C.glBindSampler(unit, id);
        recordSampler(unit, id);
    }

    public static void observeActiveTextureBind(int textureId) {
        int unit = (activeTexture() - GL13C.GL_TEXTURE0);
        recordTexture(unit, textureId);
    }
}
