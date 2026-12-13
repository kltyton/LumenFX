package com.kltyton.lumenfx.client.compat.iris.surface;

import com.kltyton.lumenfx.api.client.surface.NormalMapFilter;
import org.lwjgl.opengl.GL11C;
import org.lwjgl.opengl.GL12C;
import org.lwjgl.opengl.GL33C;

/** Owned by the live Iris entity programs. Never change filtering on the pack's textures. */
final class SurfaceMapSamplers {
    private static int discrete;
    private static int continuous;

    private SurfaceMapSamplers() {}

    static int forMap(int index, NormalMapFilter normalFilter) {
        // Only the normal map follows the author setting. Flow is continuous, zones and LabPBR IDs are discrete.
        if (index < 2 || (index == 2 && normalFilter == NormalMapFilter.NEAREST)) {
            if (discrete == 0) discrete = create(GL11C.GL_NEAREST);
            return discrete;
        }
        if (continuous == 0) continuous = create(GL11C.GL_LINEAR);
        return continuous;
    }

    private static int create(int filter) {
        int sampler = GL33C.glGenSamplers();
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_MIN_FILTER, filter);
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_MAG_FILTER, filter);
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_WRAP_S, GL12C.GL_CLAMP_TO_EDGE);
        GL33C.glSamplerParameteri(sampler, GL11C.GL_TEXTURE_WRAP_T, GL12C.GL_CLAMP_TO_EDGE);
        return sampler;
    }

    static void release() {
        if (discrete != 0) GL33C.glDeleteSamplers(discrete);
        if (continuous != 0) GL33C.glDeleteSamplers(continuous);
        discrete = continuous = 0;
    }
}
