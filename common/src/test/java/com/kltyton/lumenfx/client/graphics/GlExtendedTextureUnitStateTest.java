package com.kltyton.lumenfx.client.graphics;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class GlExtendedTextureUnitStateTest {
    private static final class MockGlDriver implements GlExtendedTextureUnitState.Ops {
        final int[] vanillaBindings;
        final int[] driverBindings = new int[192];
        int blazeActiveUnit;
        int glActiveUnit;
        int bindCalls;
        int activeCalls;
        final List<String> log = new ArrayList<>();
        final GlExtendedTextureUnitState state;

        MockGlDriver(int vanillaTextureCount) {
            this.vanillaBindings = new int[vanillaTextureCount];
            this.state = new GlExtendedTextureUnitState(this);
        }

        @Override
        public void activeTexture(int glUnit) {
            int idx = glUnit - GlExtendedTextureUnitState.GL_TEXTURE0;
            if (blazeActiveUnit != idx) {
                blazeActiveUnit = idx;
                glActiveUnit = idx;
                activeCalls++;
                log.add("active:" + idx);
            }
            state.onActiveTexture(blazeActiveUnit, vanillaBindings.length);
        }

        void bindTexture(int textureId) {
            if (state.bindTextureIfExtended(blazeActiveUnit, vanillaBindings.length, textureId)) {
                return;
            }
            if (vanillaBindings[blazeActiveUnit] != textureId) {
                vanillaBindings[blazeActiveUnit] = textureId;
                driverBindings[blazeActiveUnit] = textureId;
                bindCalls++;
                log.add("vanillaBind:" + blazeActiveUnit + "=" + textureId);
            }
        }

        void deleteTexture(int textureId) {
            for (int i = 0; i < vanillaBindings.length; i++) {
                if (vanillaBindings[i] == textureId) vanillaBindings[i] = -1;
            }
            state.onDeleteTexture(textureId);
        }

        @Override
        public void bindTexture2D(int textureId) {
            driverBindings[glActiveUnit] = textureId;
            bindCalls++;
            log.add("extBind:" + glActiveUnit + "=" + textureId);
        }
    }

    @Test
    void vanillaUnitsZeroThroughElevenPassThroughUntouched() {
        MockGlDriver gl = new MockGlDriver(12);
        for (int unit = 0; unit < 12; unit++) {
            gl.activeTexture(GlExtendedTextureUnitState.GL_TEXTURE0 + unit);
            gl.bindTexture(100 + unit);
            assertEquals(100 + unit, gl.vanillaBindings[unit]);
            assertEquals(100 + unit, gl.driverBindings[unit]);
        }
        int callsBefore = gl.activeCalls;
        gl.state.restoreUnit0IfExtended();
        assertEquals(callsBefore, gl.activeCalls, "Units < 12 must not trigger redundant restore");
        assertEquals(11, gl.blazeActiveUnit);
        assertEquals(11, gl.glActiveUnit);
    }

    @Test
    void thirteenUnitPipelineBindsUnitTwelveAndRestoresUnitZeroBeforeSkyTextureCreation() {
        MockGlDriver gl = new MockGlDriver(12);
        // Simulate GlCommandEncoder.trySetup for a 5-UTB + 8-sampler (13 total units) Niagara+TLV pipeline.
        for (int u = 0; u < 5; u++) {
            gl.activeTexture(GlExtendedTextureUnitState.GL_TEXTURE0 + u); // UTB binds GL_TEXTURE_BUFFER directly
        }
        for (int u = 5; u <= 12; u++) {
            gl.activeTexture(GlExtendedTextureUnitState.GL_TEXTURE0 + u);
            gl.bindTexture(200 + u);
        }
        assertEquals(212, gl.driverBindings[12], "Unit 12 (TlvBlueNoiseVector) must bind cleanly in OpenGL");
        assertEquals(12, gl.blazeActiveUnit);
        assertEquals(12, gl.glActiveUnit);

        // Exiting GlCommandEncoder.trySetup restores unit 0 so vanilla GlDevice.createTexture is safe.
        gl.state.restoreUnit0IfExtended();
        assertEquals(0, gl.blazeActiveUnit);
        assertEquals(0, gl.glActiveUnit);

        // Vanilla SkyRenderer.getTexture -> GlDevice.createTexture("minecraft:textures/environment/end_sky.png")
        gl.bindTexture(999);
        assertEquals(999, gl.vanillaBindings[0]);
        assertEquals(999, gl.driverBindings[0]);
    }

    @Test
    void extendedUnitDeduplicatesRedundantBindsAndInvalidatesOnDeleteTexture() {
        MockGlDriver gl = new MockGlDriver(12);
        gl.activeTexture(GlExtendedTextureUnitState.GL_TEXTURE0 + 12);
        gl.bindTexture(42);
        assertEquals(1, gl.bindCalls);

        // Redundant bind is elided.
        gl.bindTexture(42);
        assertEquals(1, gl.bindCalls);

        // Deleting texture 42 invalidates unit 12 so a recycled GL handle 42 rebinds.
        gl.deleteTexture(42);
        gl.bindTexture(42);
        assertEquals(2, gl.bindCalls);
        assertEquals(42, gl.driverBindings[12]);
    }

    @Test
    void dynamicallyGrowsBeyondInitialOverflowCapacityAndRespectsExpandedHostArray() {
        MockGlDriver gl = new MockGlDriver(12);
        gl.activeTexture(GlExtendedTextureUnitState.GL_TEXTURE0 + 95);
        gl.bindTexture(777);
        assertEquals(777, gl.driverBindings[95]);
        gl.state.restoreUnit0IfExtended();
        assertEquals(0, gl.blazeActiveUnit);
        assertEquals(0, gl.glActiveUnit);

        // If another mod (e.g. Iris) expands TEXTURES to 32, units 12..31 stay on the host path.
        MockGlDriver expanded = new MockGlDriver(32);
        expanded.activeTexture(GlExtendedTextureUnitState.GL_TEXTURE0 + 12);
        assertFalse(expanded.state.bindTextureIfExtended(12, 32, 555));
        expanded.activeTexture(GlExtendedTextureUnitState.GL_TEXTURE0 + 32);
        assertTrue(expanded.state.bindTextureIfExtended(32, 32, 556));
        assertEquals(556, expanded.driverBindings[32]);
    }
}
