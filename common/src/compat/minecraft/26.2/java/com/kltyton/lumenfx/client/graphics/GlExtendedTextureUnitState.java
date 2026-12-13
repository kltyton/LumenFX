package com.kltyton.lumenfx.client.graphics;

import com.mojang.blaze3d.opengl.GlStateManager;
import java.util.Arrays;
import org.lwjgl.opengl.GL33C;

/**
 * Extended OpenGL 2D texture-unit binding cache and active-unit guard for Minecraft 26.2.
 *
 * <p>Resolves an upstream MC 26.2 Blaze3D OpenGL mismatch:
 * {@code GlProgram.setupUniforms} assigns a single monotonic texture-unit index across both
 * {@code Uniform.Utb} (texel buffers) and {@code Uniform.Sampler} bindings with no 12-unit ceiling,
 * and {@code GlCommandEncoder.trySetup} passes {@code GL_TEXTURE0 + index} directly to
 * {@code GlStateManager._activeTexture} followed by {@code GlStateManager._bindTexture}.
 * However, {@code GlStateManager.TEXTURES} is hardcoded to length 12 ({@code 0..11}). Any pipeline
 * binding 13+ combined UTB and sampler units (e.g. GPU Niagara mesh pipelines with Translucency
 * Lighting Volume samplers) therefore:
 * <ol>
 *   <li>Leaves {@code GlStateManager.activeTexture} and driver {@code GL_ACTIVE_TEXTURE} at unit
 *       {@code >= 12} when {@code _activeTexture(GL_TEXTURE0 + 12)} executes.</li>
 *   <li>Throws {@code ArrayIndexOutOfBoundsException: Index 12 out of bounds for length 12} inside
 *       {@code GlStateManager._bindTexture}, and leaves unit 12 active so subsequent vanilla
 *       {@code GlDevice.createTexture} / {@code _bindTexture} calls crash as well.</li>
 * </ol>
 *
 * <p>Units {@code 0..TEXTURES.length - 1} continue using vanilla {@code GlStateManager.TEXTURES}
 * untouched; units {@code >= TEXTURES.length} are tracked in a dynamically grown overflow cache
 * invalidated on {@code _deleteTexture}, and {@code GlCommandEncoder.trySetup} restores unit 0
 * whenever a draw activates a unit beyond the host array length.</p>
 */
public final class GlExtendedTextureUnitState {
    public static final int GL_TEXTURE0 = 0x84C0;
    public static final int DEFAULT_BASE_UNIT_COUNT = 12;
    private static final int INITIAL_OVERFLOW_CAPACITY = 52; // covers units 12..63 without reallocation

    /** Abstraction over GL calls so all state transitions can be verified deterministically in unit tests. */
    public interface Ops {
        void bindTexture2D(int textureId);

        void activeTexture(int glUnit);
    }

    private static final Ops LIVE_GL_OPS = new Ops() {
        @Override
        public void bindTexture2D(int textureId) {
            GL33C.glBindTexture(GL33C.GL_TEXTURE_2D, textureId);
        }

        @Override
        public void activeTexture(int glUnit) {
            GlStateManager._activeTexture(glUnit);
        }
    };

    public static final GlExtendedTextureUnitState INSTANCE = new GlExtendedTextureUnitState(LIVE_GL_OPS);

    private final Ops ops;
    private int[] overflowBindings = new int[INITIAL_OVERFLOW_CAPACITY];
    private int activeUnit;
    private int baseUnitCount = DEFAULT_BASE_UNIT_COUNT;

    public GlExtendedTextureUnitState(Ops ops) {
        this.ops = ops;
    }

    /** Records the latest {@code GlStateManager.activeTexture} index and host {@code TEXTURES.length}. */
    public void onActiveTexture(int unit, int hostArrayLength) {
        updateBaseUnitCount(hostArrayLength);
        this.activeUnit = unit;
    }

    /**
     * Handles {@code GlStateManager._bindTexture(int)} when {@code activeUnit >= hostArrayLength}.
     *
     * @return {@code true} if handled via the extended unit cache; {@code false} if caller should
     *         proceed with the host {@code GlStateManager.TEXTURES[activeUnit]} path.
     */
    public boolean bindTextureIfExtended(int unit, int hostArrayLength, int textureId) {
        updateBaseUnitCount(hostArrayLength);
        this.activeUnit = unit;
        if (unit < hostArrayLength) {
            return false;
        }
        int overflowIndex = unit - hostArrayLength;
        ensureCapacity(overflowIndex);
        if (this.overflowBindings[overflowIndex] != textureId) {
            this.overflowBindings[overflowIndex] = textureId;
            this.ops.bindTexture2D(textureId);
        }
        return true;
    }

    /** Mirrors {@code GlStateManager._deleteTexture(int)} invalidation across extended texture units. */
    public void onDeleteTexture(int textureId) {
        int[] bindings = this.overflowBindings;
        for (int i = 0; i < bindings.length; i++) {
            if (bindings[i] == textureId) {
                bindings[i] = -1;
            }
        }
    }

    /**
     * Restores {@code GL_TEXTURE0} through {@code GlStateManager._activeTexture} if the current
     * active texture unit lies outside the host {@code TEXTURES} array, keeping both Blaze3D's
     * state cache and native {@code GL_ACTIVE_TEXTURE} safe for subsequent vanilla and mod calls.
     */
    public void restoreUnit0IfExtended() {
        if (this.activeUnit >= this.baseUnitCount) {
            this.ops.activeTexture(GL_TEXTURE0);
            this.activeUnit = 0;
        }
    }

    public int activeUnit() {
        return this.activeUnit;
    }

    public int baseUnitCount() {
        return this.baseUnitCount;
    }

    private void updateBaseUnitCount(int hostArrayLength) {
        if (hostArrayLength > 0 && hostArrayLength != this.baseUnitCount) {
            this.baseUnitCount = hostArrayLength;
            Arrays.fill(this.overflowBindings, -1);
        }
    }

    private void ensureCapacity(int overflowIndex) {
        if (overflowIndex < this.overflowBindings.length) {
            return;
        }
        int newCapacity = Math.max(overflowIndex + 16, this.overflowBindings.length * 2);
        this.overflowBindings = Arrays.copyOf(this.overflowBindings, newCapacity);
    }
}
