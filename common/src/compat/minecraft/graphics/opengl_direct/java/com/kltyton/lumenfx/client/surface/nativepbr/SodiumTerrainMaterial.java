package com.kltyton.lumenfx.client.surface.nativepbr;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import org.lwjgl.opengl.GL33C;

/** Optional GL terrain bridge. Atlas views belong to the current frame, uniforms to this renderer. */
public final class SodiumTerrainMaterial {
    private static final int FIRST_UNIT = 6;
    private static int normal;
    private static int specular;
    private final Int2ObjectOpenHashMap<Uniforms> programs = new Int2ObjectOpenHashMap<>();
    private final int[] textures = new int[2];
    private final int[] samplers = new int[2];
    private int active = -1;

    private record Uniforms(int enabled, int normal, int specular) {
        Uniforms(int program) {
            this(GL33C.glGetUniformLocation(program, "LfxPbrActive"),
                    GL33C.glGetUniformLocation(program, "LfxPbrNormal"),
                    GL33C.glGetUniformLocation(program, "LfxPbrSpecular"));
        }
    }

    static void atlas(int n, int s) {
        normal = n;
        specular = s;
    }

    public void bind() {
        if (normal == 0 || specular == 0 || !NativePbrRuntime.active()) return;
        int program = GL33C.glGetInteger(GL33C.GL_CURRENT_PROGRAM);
        if (program == 0) return;
        Uniforms uniforms = programs.computeIfAbsent(program, (int id) -> new Uniforms(id));
        if (uniforms.enabled < 0 || uniforms.normal < 0 || uniforms.specular < 0) return;
        int previous = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        for (int i = 0; i < 2; i++) {
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT + i);
            textures[i] = GL33C.glGetInteger(GL33C.GL_TEXTURE_BINDING_2D);
            samplers[i] = GL33C.glGetInteger(GL33C.GL_SAMPLER_BINDING);
            GL33C.glBindSampler(FIRST_UNIT + i, 0);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, i == 0 ? normal : specular);
        }
        GL33C.glActiveTexture(previous);
        GL33C.glUniform1i(uniforms.normal, FIRST_UNIT);
        GL33C.glUniform1i(uniforms.specular, FIRST_UNIT + 1);
        active = uniforms.enabled;
        GL33C.glUniform1i(active, 1);
    }

    public void restore() {
        if (active < 0) return;
        GL33C.glUniform1i(active, 0);
        active = -1;
        int previous = GL33C.glGetInteger(GL33C.GL_ACTIVE_TEXTURE);
        for (int i = 0; i < 2; i++) {
            GL33C.glActiveTexture(GL33C.GL_TEXTURE0 + FIRST_UNIT + i);
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, textures[i]);
            GL33C.glBindSampler(FIRST_UNIT + i, samplers[i]);
        }
        GL33C.glActiveTexture(previous);
    }
}
