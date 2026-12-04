package com.kltyton.lumenfx.client.graphics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

final class GlIndexedBlendStateTest {
    private static final int GL_SRC_ALPHA = 0x0302;
    private static final int GL_ONE_MINUS_SRC_ALPHA = 0x0303;
    private static final int GL_DST_COLOR = 0x0306;
    private static final int GL_FUNC_SUBTRACT = 0x800A;
    private static final int GL_MAX = 0x8008;

    private record TargetSpec(boolean blend, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha,
                              int modeRgb, int modeAlpha) {
        static TargetSpec opaque() {
            return new TargetSpec(false, 0, 0, 0, 0, 0, 0);
        }

        static TargetSpec translucent() {
            return new TargetSpec(true, GL_SRC_ALPHA, GL_ONE_MINUS_SRC_ALPHA,
                    GlIndexedBlendState.GL_ONE, GL_ONE_MINUS_SRC_ALPHA,
                    GlIndexedBlendState.GL_FUNC_ADD, GlIndexedBlendState.GL_FUNC_ADD);
        }

        static TargetSpec overlay() {
            return new TargetSpec(true, GL_SRC_ALPHA, GlIndexedBlendState.GL_ONE,
                    GlIndexedBlendState.GL_ONE, GlIndexedBlendState.GL_ZERO,
                    GlIndexedBlendState.GL_FUNC_ADD, GlIndexedBlendState.GL_FUNC_ADD);
        }

        static TargetSpec custom(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha, int modeRgb, int modeAlpha) {
            return new TargetSpec(true, srcRgb, dstRgb, srcAlpha, dstAlpha, modeRgb, modeAlpha);
        }
    }

    /**
     * Faithful OpenGL 3.3 / 4.0 draw-buffer blend harness mirroring MC 26.2's GlStateManager + GlCommandEncoder.
     */
    private static final class MockGlDriver implements GlIndexedBlendState.Ops {
        final boolean indexedFuncSupported;
        final boolean[] glEnabled = new boolean[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        final int[] glSrcRgb = new int[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        final int[] glDstRgb = new int[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        final int[] glSrcAlpha = new int[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        final int[] glDstAlpha = new int[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        final int[] glModeRgb = new int[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        final int[] glModeAlpha = new int[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        int globalEnableCalls;
        int globalDisableCalls;
        int indexedEnableCalls;
        int indexedDisableCalls;
        int globalFuncCalls;
        int indexedFuncCalls;
        int globalEqCalls;
        int indexedEqCalls;

        final GlIndexedBlendState state;
        final MockBooleanState[] vanillaStates = new MockBooleanState[GlIndexedBlendState.MAX_DRAW_BUFFERS];
        int vanillaSrcRgb = GlIndexedBlendState.GL_ONE;
        int vanillaDstRgb = GlIndexedBlendState.GL_ZERO;
        int vanillaSrcAlpha = GlIndexedBlendState.GL_ONE;
        int vanillaDstAlpha = GlIndexedBlendState.GL_ZERO;
        int vanillaModeRgb = GlIndexedBlendState.GL_FUNC_ADD;
        int vanillaModeAlpha = GlIndexedBlendState.GL_FUNC_ADD;
        boolean irisBlendLocked;

        MockGlDriver(boolean indexedFuncSupported) {
            this.indexedFuncSupported = indexedFuncSupported;
            Arrays.fill(this.glSrcRgb, GlIndexedBlendState.GL_ONE);
            Arrays.fill(this.glDstRgb, GlIndexedBlendState.GL_ZERO);
            Arrays.fill(this.glSrcAlpha, GlIndexedBlendState.GL_ONE);
            Arrays.fill(this.glDstAlpha, GlIndexedBlendState.GL_ZERO);
            Arrays.fill(this.glModeRgb, GlIndexedBlendState.GL_FUNC_ADD);
            Arrays.fill(this.glModeAlpha, GlIndexedBlendState.GL_FUNC_ADD);
            this.state = new GlIndexedBlendState(this);
            for (int i = 0; i < GlIndexedBlendState.MAX_DRAW_BUFFERS; i++) {
                this.vanillaStates[i] = new MockBooleanState(this);
                this.state.registerBlendBooleanState(this.vanillaStates[i]);
            }
        }

        @Override
        public void enableBlendGlobal() {
            this.globalEnableCalls++;
            Arrays.fill(this.glEnabled, true);
        }

        @Override
        public void disableBlendGlobal() {
            this.globalDisableCalls++;
            Arrays.fill(this.glEnabled, false);
        }

        @Override
        public void enableBlendIndexed(int index) {
            this.indexedEnableCalls++;
            this.glEnabled[index] = true;
        }

        @Override
        public void disableBlendIndexed(int index) {
            this.indexedDisableCalls++;
            this.glEnabled[index] = false;
        }

        @Override
        public boolean supportsIndexedBlendFunc() {
            return this.indexedFuncSupported;
        }

        @Override
        public void blendFuncSeparateGlobal(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
            this.globalFuncCalls++;
            Arrays.fill(this.glSrcRgb, srcRgb);
            Arrays.fill(this.glDstRgb, dstRgb);
            Arrays.fill(this.glSrcAlpha, srcAlpha);
            Arrays.fill(this.glDstAlpha, dstAlpha);
        }

        @Override
        public void blendFuncSeparateIndexed(int index, int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
            this.indexedFuncCalls++;
            this.glSrcRgb[index] = srcRgb;
            this.glDstRgb[index] = dstRgb;
            this.glSrcAlpha[index] = srcAlpha;
            this.glDstAlpha[index] = dstAlpha;
        }

        @Override
        public void blendEquationSeparateGlobal(int modeRgb, int modeAlpha) {
            this.globalEqCalls++;
            Arrays.fill(this.glModeRgb, modeRgb);
            Arrays.fill(this.glModeAlpha, modeAlpha);
        }

        @Override
        public void blendEquationSeparateIndexed(int index, int modeRgb, int modeAlpha) {
            this.indexedEqCalls++;
            this.glModeRgb[index] = modeRgb;
            this.glModeAlpha[index] = modeAlpha;
        }

        void enableBlend(int index) {
            if (this.irisBlendLocked) {
                return;
            }
            MockBooleanState bs = this.vanillaStates[index];
            this.state.runBlendToggle(index, true, bs, () -> bs.setEnabled(true));
        }

        void disableBlend(int index) {
            if (this.irisBlendLocked) {
                return;
            }
            MockBooleanState bs = this.vanillaStates[index];
            this.state.runBlendToggle(index, false, bs, () -> bs.setEnabled(false));
        }

        void blendFuncSeparate(int srcRgb, int dstRgb, int srcAlpha, int dstAlpha) {
            if (this.irisBlendLocked) {
                return;
            }
            if (srcRgb != this.vanillaSrcRgb || dstRgb != this.vanillaDstRgb
                    || srcAlpha != this.vanillaSrcAlpha || dstAlpha != this.vanillaDstAlpha) {
                this.vanillaSrcRgb = srcRgb;
                this.vanillaDstRgb = dstRgb;
                this.vanillaSrcAlpha = srcAlpha;
                this.vanillaDstAlpha = dstAlpha;
                this.state.onGlBlendFuncSeparate(srcRgb, dstRgb, srcAlpha, dstAlpha);
            }
            this.state.ensureBlendFuncCoherent(srcRgb, dstRgb, srcAlpha, dstAlpha);
        }

        void blendEquationSeparate(int modeRgb, int modeAlpha) {
            if (this.irisBlendLocked) {
                return;
            }
            if (modeRgb != this.vanillaModeRgb || modeAlpha != this.vanillaModeAlpha) {
                this.vanillaModeRgb = modeRgb;
                this.vanillaModeAlpha = modeAlpha;
                this.state.onGlBlendEquationSeparate(modeRgb, modeAlpha);
            }
            this.state.ensureBlendEquationCoherent(modeRgb, modeAlpha);
        }

        /** Mirrors GlCommandEncoder.applyPipelineState wrapped by GlCommandEncoderBlendMixin. */
        void applyPipeline(TargetSpec... targets) {
            for (int i = 0; i < targets.length; i++) {
                TargetSpec t = targets[i];
                if (t.blend()) {
                    if (targets.length > 1) {
                        boolean prev = this.state.enterMultiTargetApply();
                        try {
                            enableBlend(i);
                        } finally {
                            this.state.exitMultiTargetApply(prev);
                        }
                        if (i == 0) {
                            int prevFunc = this.state.enterIndexedFunc(0);
                            try {
                                blendFuncSeparate(t.srcRgb(), t.dstRgb(), t.srcAlpha(), t.dstAlpha());
                            } finally {
                                this.state.exitIndexedFunc(prevFunc);
                            }
                            int prevEq = this.state.enterIndexedEquation(0);
                            try {
                                blendEquationSeparate(t.modeRgb(), t.modeAlpha());
                            } finally {
                                this.state.exitIndexedEquation(prevEq);
                            }
                        } else {
                            this.state.blendFuncSeparateIndexed(i, t.srcRgb(), t.dstRgb(), t.srcAlpha(), t.dstAlpha());
                            this.state.blendEquationSeparateIndexed(i, t.modeRgb(), t.modeAlpha());
                        }
                    } else {
                        enableBlend(i);
                        blendFuncSeparate(t.srcRgb(), t.dstRgb(), t.srcAlpha(), t.dstAlpha());
                        blendEquationSeparate(t.modeRgb(), t.modeAlpha());
                    }
                } else if (targets.length > 1) {
                    boolean prev = this.state.enterMultiTargetApply();
                    try {
                        disableBlend(i);
                    } finally {
                        this.state.exitMultiTargetApply(prev);
                    }
                } else {
                    disableBlend(i);
                }
            }
        }

        void assertVanillaStatesMatchGl() {
            boolean[] vanilla = new boolean[GlIndexedBlendState.MAX_DRAW_BUFFERS];
            for (int i = 0; i < GlIndexedBlendState.MAX_DRAW_BUFFERS; i++) {
                vanilla[i] = this.vanillaStates[i].enabled;
            }
            assertArrayEquals(this.glEnabled, vanilla, "GlStateManager BooleanState cache diverged from OpenGL");
        }
    }

    private static final class MockBooleanState implements GlBooleanStateAccess {
        private final MockGlDriver driver;
        boolean enabled;
        boolean irisStateUnknown;

        MockBooleanState(MockGlDriver driver) {
            this.driver = driver;
        }

        void setEnabled(boolean target) {
            if (this.irisStateUnknown) {
                // Mirrors Iris MixinBooleanState: directly invokes global GL11.glEnable/glDisable and cancels vanilla.
                this.irisStateUnknown = false;
                this.enabled = target;
                if (target) {
                    this.driver.enableBlendGlobal();
                } else {
                    this.driver.disableBlendGlobal();
                }
                return;
            }
            if (target != this.enabled) {
                this.enabled = target;
                this.driver.state.onBooleanStateGlToggle(target);
            }
        }

        @Override
        public boolean lumenfx$isEnabled() {
            return this.enabled;
        }

        @Override
        public void lumenfx$syncEnabledWithoutGl(boolean enabled) {
            this.enabled = enabled;
        }
    }

    @Test
    void twilightSkyMrtSequencePreservesAttachment0BlendForMoonAndStars() {
        MockGlDriver gl = new MockGlDriver(true);

        // 1. SkyDisc (opaque, 4 attachments)
        gl.applyPipeline(TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertFalse(gl.glEnabled[0]);
        assertFalse(gl.glEnabled[2]);
        gl.assertVanillaStatesMatchGl();

        // 2. Sunrise/Sunset (TRANSLUCENT on att0 & att2)
        gl.applyPipeline(TargetSpec.translucent(), TargetSpec.opaque(), TargetSpec.translucent(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0]);
        assertFalse(gl.glEnabled[1]);
        assertTrue(gl.glEnabled[2]);
        assertFalse(gl.glEnabled[3]);
        gl.assertVanillaStatesMatchGl();

        // 3. Sky sun (OVERLAY on att0, att2 disabled) — upstream MC 26.2 bug disabled att0 here!
        gl.applyPipeline(TargetSpec.overlay(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0], "Disabling blend on attachment 2 must not disable attachment 0");
        assertFalse(gl.glEnabled[2]);
        assertEquals(GL_SRC_ALPHA, gl.glSrcRgb[0]);
        assertEquals(GlIndexedBlendState.GL_ONE, gl.glDstRgb[0]);
        gl.assertVanillaStatesMatchGl();

        // 4. Sky moon & 5. Stars (OVERLAY on att0, att2 disabled)
        gl.applyPipeline(TargetSpec.overlay(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0], "Sky moon must keep attachment 0 blending enabled");
        gl.applyPipeline(TargetSpec.overlay(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0], "Stars must keep attachment 0 blending enabled");
        gl.assertVanillaStatesMatchGl();

        // 6. Translucent water/particles re-enables att2
        gl.applyPipeline(TargetSpec.translucent(), TargetSpec.opaque(), TargetSpec.translucent(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0]);
        assertTrue(gl.glEnabled[2]);
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, gl.glDstRgb[0]);
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, gl.glDstRgb[2]);
        gl.assertVanillaStatesMatchGl();

        // 7. Post-capture single-target opaque pass globally disables blend and syncs all 8 slots
        gl.applyPipeline(TargetSpec.opaque());
        for (int i = 0; i < GlIndexedBlendState.MAX_DRAW_BUFFERS; i++) {
            assertFalse(gl.glEnabled[i]);
        }
        gl.assertVanillaStatesMatchGl();

        // 8. Next frame without particle lights: single-target Sky moon
        gl.applyPipeline(TargetSpec.overlay());
        assertTrue(gl.glEnabled[0]);
        assertEquals(GL_SRC_ALPHA, gl.glSrcRgb[0]);
        assertEquals(GlIndexedBlendState.GL_ONE, gl.glDstRgb[0]);
        gl.assertVanillaStatesMatchGl();
    }

    @Test
    void materialResponseSevenAttachmentTransitionPreservesAttachment0() {
        MockGlDriver gl = new MockGlDriver(true);

        // 7-attachment capture with materialResponse: att0, att2, att5, att6 translucent
        gl.applyPipeline(
                TargetSpec.translucent(), TargetSpec.opaque(), TargetSpec.translucent(),
                TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.translucent(), TargetSpec.translucent());
        assertTrue(gl.glEnabled[0]);
        assertTrue(gl.glEnabled[2]);
        assertTrue(gl.glEnabled[5]);
        assertTrue(gl.glEnabled[6]);
        gl.assertVanillaStatesMatchGl();

        // Non-affine OVERLAY turns off att2, att5, att6 while keeping att0 enabled
        gl.applyPipeline(
                TargetSpec.overlay(), TargetSpec.opaque(), TargetSpec.opaque(),
                TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0]);
        for (int i = 1; i < 7; i++) {
            assertFalse(gl.glEnabled[i], "Auxiliary attachment " + i + " should be disabled");
        }
        gl.assertVanillaStatesMatchGl();
    }

    @Test
    void distinctPerAttachmentFuncsAndEquationsStayIsolatedAndResyncOnSingleTarget() {
        MockGlDriver gl = new MockGlDriver(true);

        TargetSpec att0 = TargetSpec.translucent();
        TargetSpec att2 = TargetSpec.custom(GL_DST_COLOR, GlIndexedBlendState.GL_ONE,
                GlIndexedBlendState.GL_ONE, GlIndexedBlendState.GL_ONE, GL_FUNC_SUBTRACT, GL_MAX);

        gl.applyPipeline(att0, TargetSpec.opaque(), att2, TargetSpec.opaque());
        assertEquals(GL_SRC_ALPHA, gl.glSrcRgb[0]);
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, gl.glDstRgb[0]);
        assertEquals(GlIndexedBlendState.GL_FUNC_ADD, gl.glModeRgb[0]);
        assertEquals(GL_DST_COLOR, gl.glSrcRgb[2]);
        assertEquals(GlIndexedBlendState.GL_ONE, gl.glDstRgb[2]);
        assertEquals(GL_FUNC_SUBTRACT, gl.glModeRgb[2]);
        assertEquals(GL_MAX, gl.glModeAlpha[2]);

        // Subsequent single-target pass using att0's SAME factors/equations must still restore global coherence
        int prevGlobalFunc = gl.globalFuncCalls;
        int prevGlobalEq = gl.globalEqCalls;
        gl.applyPipeline(att0);
        assertEquals(prevGlobalFunc + 1, gl.globalFuncCalls);
        assertEquals(prevGlobalEq + 1, gl.globalEqCalls);
        for (int i = 0; i < GlIndexedBlendState.MAX_DRAW_BUFFERS; i++) {
            assertEquals(GL_SRC_ALPHA, gl.glSrcRgb[i]);
            assertEquals(GL_ONE_MINUS_SRC_ALPHA, gl.glDstRgb[i]);
            assertEquals(GlIndexedBlendState.GL_FUNC_ADD, gl.glModeRgb[i]);
            assertEquals(GlIndexedBlendState.GL_FUNC_ADD, gl.glModeAlpha[i]);
        }
        gl.assertVanillaStatesMatchGl();
    }

    @Test
    void pureGl33FallbackProtectsBlendedAttachment0AndSupportsOpaqueAttachment0() {
        MockGlDriver gl = new MockGlDriver(false);

        TargetSpec att0 = TargetSpec.overlay();
        TargetSpec att2 = TargetSpec.translucent();

        // When att0 is blended, att2 must not clobber att0's global factors on pure GL 3.3
        gl.applyPipeline(att0, TargetSpec.opaque(), att2, TargetSpec.opaque());
        assertTrue(gl.glEnabled[0]);
        assertTrue(gl.glEnabled[2]);
        assertEquals(GL_SRC_ALPHA, gl.glSrcRgb[0]);
        assertEquals(GlIndexedBlendState.GL_ONE, gl.glDstRgb[0]);
        assertEquals(0, gl.indexedFuncCalls);

        // When att0 is opaque and att2 is blended, pure GL 3.3 applies att2's factors globally
        gl.applyPipeline(TargetSpec.opaque(), TargetSpec.opaque(), att2, TargetSpec.opaque());
        assertFalse(gl.glEnabled[0]);
        assertTrue(gl.glEnabled[2]);
        assertEquals(GL_ONE_MINUS_SRC_ALPHA, gl.glDstRgb[2]);

        // Next single-target draw matching att0's stale cached vanilla factors must re-emit global func
        gl.applyPipeline(att0);
        assertTrue(gl.glEnabled[0]);
        assertEquals(GlIndexedBlendState.GL_ONE, gl.glDstRgb[0]);
        gl.assertVanillaStatesMatchGl();
    }

    @Test
    void singleTargetToggleAfterDivergentMrtResynchronizesAllSlots() {
        MockGlDriver gl = new MockGlDriver(true);

        // MRT leaves att0=true, att1..7=false
        gl.applyPipeline(TargetSpec.overlay(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0]);
        assertFalse(gl.glEnabled[1]);

        // Single-target enable(0) hits slot 0 cache, yet must synchronize divergent slots globally
        int prevGlobalEnable = gl.globalEnableCalls;
        gl.applyPipeline(TargetSpec.overlay());
        assertEquals(prevGlobalEnable + 1, gl.globalEnableCalls);
        for (int i = 0; i < GlIndexedBlendState.MAX_DRAW_BUFFERS; i++) {
            assertTrue(gl.glEnabled[i]);
        }
        gl.assertVanillaStatesMatchGl();
    }

    @Test
    void irisStateUnknownAndBlendLockInteropStaysCoherent() {
        MockGlDriver gl = new MockGlDriver(true);

        // Divergent MRT state first
        gl.applyPipeline(TargetSpec.translucent(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0]);
        assertFalse(gl.glEnabled[2]);

        // Iris blend lock blocks GlStateManager._enableBlend/_disableBlend/_blendFuncSeparate cleanly
        gl.irisBlendLocked = true;
        int beforeDisable = gl.globalDisableCalls + gl.indexedDisableCalls;
        gl.applyPipeline(TargetSpec.opaque());
        assertEquals(beforeDisable, gl.globalDisableCalls + gl.indexedDisableCalls);
        gl.irisBlendLocked = false;

        // Iris restoreBlend marks slot 0 stateUnknown and calls _disableBlend(0)
        gl.vanillaStates[0].irisStateUnknown = true;
        gl.disableBlend(0);
        for (int i = 0; i < GlIndexedBlendState.MAX_DRAW_BUFFERS; i++) {
            assertFalse(gl.glEnabled[i]);
        }
        gl.assertVanillaStatesMatchGl();

        // Subsequent MRT draw starts cleanly from synchronized state
        gl.applyPipeline(TargetSpec.overlay(), TargetSpec.opaque(), TargetSpec.opaque(), TargetSpec.opaque());
        assertTrue(gl.glEnabled[0]);
        assertFalse(gl.glEnabled[2]);
        gl.assertVanillaStatesMatchGl();
    }
}
