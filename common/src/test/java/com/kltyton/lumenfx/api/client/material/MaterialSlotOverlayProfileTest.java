package com.kltyton.lumenfx.api.client.material;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.Association;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class MaterialSlotOverlayProfileTest {
    @AfterEach
    void cleanup() {
        MaterialSlotParameters.clearAll();
    }

    @Test
    void gatesZeroNegativeAndUnrelatedParameters() {
        Object target = new Object();
        MaterialSlotOverlayProfile profile = MaterialSlotOverlayProfile.builder()
                .slot(0, 0, Association.BLEND)
                .strengthParameter("EffectOverallStrength")
                .normalStrength(2.0f)
                .normalFresnelPower(3.0f)
                .vertexFresnelPower(3.0f)
                .emissiveColor(1.057292f, 3.0f, 1.376284f)
                .detailScale(1.0f, 10.0f)
                .detailScroll(0.1f, 0.0f)
                .dissolveRange(0.2f, 0.5f)
                .detailChannel(0.0f, 1.0f, 0.0f, 0.0f)
                .build();

        assertNull(profile.evaluate(target));
        assertEquals(0.0f, profile.resolveStrength(target));

        // Unrelated parameter and wrong association must not activate the blend overlay
        MaterialSlotParameters.setScalar(target, 0, 0, Association.BLEND, "Default_Muult", 2.5f);
        MaterialSlotParameters.setScalar(target, 0, 0, Association.LAYER, "EffectOverallStrength", 1.0f);
        assertNull(profile.evaluate(target));

        // Ignite ramp
        MaterialSlotParameters.setScalar(target, 0, 0, Association.BLEND, "EffectOverallStrength", 0.5f);
        MaterialSlotOverlayState mid = profile.evaluate(target);
        assertNotNull(mid);
        assertEquals(0.5f, mid.strength(), 1.0e-6f);
        assertEquals(2.0f, mid.normalStrength(), 1.0e-6f);
        assertEquals(3.0f, mid.emissiveG(), 1.0e-6f);

        MaterialSlotParameters.setScalar(target, 0, 0, Association.BLEND, "EffectOverallStrength", 1.0f);
        MaterialSlotOverlayState peak = profile.evaluate(target);
        assertNotNull(peak);
        assertEquals(1.0f, peak.strength(), 1.0e-6f);

        // Quench negative / zero disables overlay cleanly
        MaterialSlotParameters.setScalar(target, 0, 0, Association.BLEND, "EffectOverallStrength", -0.1f);
        assertNull(profile.evaluate(target));
        assertNull(profile.evaluate(0.0f));
        assertNull(profile.evaluate(Float.NaN));

        // Cleanup restores inactive state
        MaterialSlotParameters.setScalar(target, 0, 0, Association.BLEND, "EffectOverallStrength", 0.75f);
        assertNotNull(profile.evaluate(target));
        MaterialSlotParameters.clear(target);
        assertNull(profile.evaluate(target));
    }

    @Test
    void writesExactStd140LayoutAndDynamicOverrides() {
        Object target = new Object();
        MaterialSlotOverlayProfile profile = MaterialSlotOverlayProfile.builder()
                .slot(0, 0, Association.BLEND)
                .strengthParameter("EffectOverallStrength")
                .emissiveColorParameter("DynamicTint")
                .normalStrengthParameter("NormalPower")
                .lightmapMix(0.35f)
                .lightmapFloor(0.2f)
                .invertAreaMask(true)
                .additive(false)
                .build();

        MaterialSlotParameters.setScalar(target, 0, 0, Association.BLEND, "EffectOverallStrength", 0.8f);
        MaterialSlotParameters.setVector4(target, 0, 0, Association.BLEND, "DynamicTint", 0.5f, 1.5f, 2.0f, 2.0f);
        MaterialSlotParameters.setScalar(target, 0, 0, Association.BLEND, "NormalPower", 1.75f);

        MaterialSlotOverlayState state = profile.evaluate(target);
        assertNotNull(state);
        assertEquals(1.0f, state.emissiveR(), 1.0e-6f);
        assertEquals(3.0f, state.emissiveG(), 1.0e-6f);
        assertEquals(4.0f, state.emissiveB(), 1.0e-6f);
        assertEquals(1.75f, state.normalStrength(), 1.0e-6f);

        ByteBuffer buf = ByteBuffer.allocate(MaterialSlotOverlayState.STD140_BYTES).order(ByteOrder.nativeOrder());
        state.writeStd140(buf, 12.5f);
        assertEquals(MaterialSlotOverlayState.STD140_BYTES, buf.position());
        buf.flip();
        assertEquals(0.8f, buf.getFloat(0), 1.0e-6f);
        assertEquals(1.75f, buf.getFloat(4), 1.0e-6f);
        assertEquals(1.0f, buf.getFloat(16), 1.0e-6f);
        assertEquals(3.0f, buf.getFloat(20), 1.0e-6f);
        assertEquals(4.0f, buf.getFloat(24), 1.0e-6f);
        assertEquals(0.35f, buf.getFloat(28), 1.0e-6f);
        assertEquals(12.5f, buf.getFloat(60), 1.0e-6f);
        assertEquals(1.0f, buf.getFloat(96), 1.0e-6f); // invertAreaMask
        assertEquals(1.0f, buf.getFloat(100), 1.0e-6f); // translucentAlpha
    }
}
