package com.kltyton.lumenfx.client.simulation.niagara.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentOwner;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.EffectComponent;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentEvent;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentEvent.Phase;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.Association;
import com.kltyton.lumenfx.api.client.parameter.MaterialSlotParameters.SlotKey;
import com.kltyton.lumenfx.api.client.parameter.NiagaraComponentMaterialDriver;
import com.kltyton.lumenfx.client.component.SceneEffectComponent;
import java.util.ArrayList;
import java.util.Map;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class MaterialSlotParametersDriverTest {
    private static final String DRIVER_CLASS = "/TestPlugin/BP_MaterialScalarDriver.BP_MaterialScalarDriver_C";

    private static final ComponentOwner NOOP_OWNER = new ComponentOwner() {
        @Override public boolean alive() { return true; }
        @Override public double time() { return 0.0; }
        @Override public void attach(EffectComponent component) { }
        @Override public void setLifeSpan(EffectComponent component, float seconds, Runnable expired) { }
        @Override public void destroy() { }
    };

    @AfterEach
    void tearDown() {
        MaterialSlotParameters.clearAll();
    }

    @Test
    void lifecycleWritesStartTickEndAndPreservesOnDestroyWhenPersistEnabled() {
        Object target = "mesh-target-lifecycle";
        var recorded = new ArrayList<Map.Entry<SlotKey, Float>>();
        var driver = NiagaraComponentMaterialDriver.builder(target)
                .defaultSlotIndex(1)
                .defaultLayerIndex(2)
                .defaultAssociation(Association.LAYER)
                .onScalarChanged((key, value) -> recorded.add(Map.entry(key, value)))
                .build();

        JsonObject template = JsonParser.parseString("""
                {
                  "ParameterName": "GlowIntensity",
                  "ParamVal_Start": 0.15,
                  "ParamVal_End": 1.0
                }
                """).getAsJsonObject();

        driver.accept(event(Phase.ACTIVATED, DRIVER_CLASS, template, Map.of()));
        assertEquals(0.15f, MaterialSlotParameters.getScalar(target, 1, 2, Association.LAYER, "glowintensity", -1f), 1e-6f);

        driver.accept(event(Phase.UPDATED, DRIVER_CLASS, template, Map.of(
                "ParamVal", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.65f, 0, 0, 0))));
        assertEquals(0.65f, MaterialSlotParameters.getScalar(target, 1, 2, Association.LAYER, "GLOWINTENSITY", -1f), 1e-6f);

        driver.accept(event(Phase.DEACTIVATED, DRIVER_CLASS, template, Map.of()));
        assertEquals(1.0f, MaterialSlotParameters.getScalar(target, 1, 2, Association.LAYER, "GlowIntensity", -1f), 1e-6f);

        driver.accept(event(Phase.DESTROYED, DRIVER_CLASS, template, Map.of()));
        assertTrue(MaterialSlotParameters.hasScalar(target, 1, 2, Association.LAYER, "GlowIntensity"));
        assertEquals(1.0f, MaterialSlotParameters.getScalar(target, 1, 2, Association.LAYER, "GlowIntensity", -1f), 1e-6f);

        assertEquals(3, recorded.size());
        assertEquals(0.15f, recorded.get(0).getValue(), 1e-6f);
        assertEquals(0.65f, recorded.get(1).getValue(), 1e-6f);
        assertEquals(1.0f, recorded.get(2).getValue(), 1e-6f);
    }

    @Test
    void sequentialActivateAndQuenchDriversOverwriteSameSlotKeyCleanly() {
        Object target = "mesh-target-sequential";
        var igniteDriver = NiagaraComponentMaterialDriver.bind(target, 0, 1);
        var quenchDriver = NiagaraComponentMaterialDriver.bind(target, 0, 1);

        JsonObject igniteTemplate = JsonParser.parseString("""
                {
                  "ParamName": "SurfaceHeat",
                  "Association": "EMaterialParameterAssociation::LayerParameter",
                  "ParamVal_Start": 0.0,
                  "ParamVal_End": 1.0
                }
                """).getAsJsonObject();
        igniteDriver.accept(event(Phase.ACTIVATED, DRIVER_CLASS, igniteTemplate, Map.of()));
        igniteDriver.accept(event(Phase.UPDATED, DRIVER_CLASS, igniteTemplate, Map.of(
                "ParamVal", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.5f, 0, 0, 0))));
        igniteDriver.accept(event(Phase.DEACTIVATED, DRIVER_CLASS, igniteTemplate, Map.of()));
        igniteDriver.accept(event(Phase.DESTROYED, DRIVER_CLASS, igniteTemplate, Map.of()));
        assertEquals(1.0f, MaterialSlotParameters.getScalar(target, 0, 1, Association.LAYER, "SurfaceHeat", -1f), 1e-6f);

        JsonObject quenchTemplate = JsonParser.parseString("""
                {
                  "ParameterName": "surfaceheat",
                  "Association": "LayerParameter",
                  "ParamVal_Start": 1.0,
                  "ParamVal_End": 0.0
                }
                """).getAsJsonObject();
        quenchDriver.accept(event(Phase.ACTIVATED, DRIVER_CLASS, quenchTemplate, Map.of()));
        assertEquals(1.0f, MaterialSlotParameters.getScalar(target, 0, 1, Association.LAYER, "SurfaceHeat", -1f), 1e-6f);
        quenchDriver.accept(event(Phase.UPDATED, DRIVER_CLASS, quenchTemplate, Map.of(
                "ParamVal", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.25f, 0, 0, 0))));
        assertEquals(0.25f, MaterialSlotParameters.getScalar(target, 0, 1, Association.LAYER, "SurfaceHeat", -1f), 1e-6f);
        quenchDriver.accept(event(Phase.DEACTIVATED, DRIVER_CLASS, quenchTemplate, Map.of()));
        quenchDriver.accept(event(Phase.DESTROYED, DRIVER_CLASS, quenchTemplate, Map.of()));
        assertEquals(0.0f, MaterialSlotParameters.getScalar(target, 0, 1, Association.LAYER, "SurfaceHeat", -1f), 1e-6f);
        assertEquals(1, MaterialSlotParameters.snapshotAllScalars(target).size());
    }

    @Test
    void deactivateWithoutEndPropertyPreservesFinalCurveValue() {
        Object target = "mesh-target-no-end";
        var driver = NiagaraComponentMaterialDriver.bind(target);
        JsonObject template = JsonParser.parseString("""
                {
                  "ParameterName": "BlendWeight",
                  "ParamVal": 0.0
                }
                """).getAsJsonObject();

        driver.accept(event(Phase.UPDATED, DRIVER_CLASS, template, Map.of(
                "ParamVal", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.88f, 0, 0, 0))));
        driver.accept(event(Phase.DEACTIVATED, DRIVER_CLASS, template, Map.of()));
        driver.accept(event(Phase.DESTROYED, DRIVER_CLASS, template, Map.of()));
        assertEquals(0.88f, MaterialSlotParameters.getScalar(target, 0, 0, Association.LAYER, "BlendWeight", -1f), 1e-6f);
    }

    @Test
    void persistDisabledRemovesParameterOnDeactivate() {
        Object target = "mesh-target-ephemeral";
        var driver = NiagaraComponentMaterialDriver.builder(target)
                .persistOnDeactivate(false)
                .build();
        JsonObject template = JsonParser.parseString("""
                {
                  "ParameterName": "PulseAlpha",
                  "ParamVal_Start": 0.2,
                  "ParamVal_End": 0.9
                }
                """).getAsJsonObject();

        driver.accept(event(Phase.ACTIVATED, DRIVER_CLASS, template, Map.of()));
        assertTrue(MaterialSlotParameters.hasScalar(target, 0, 0, Association.LAYER, "PulseAlpha"));

        driver.accept(event(Phase.UPDATED, DRIVER_CLASS, template, Map.of(
                "ParamVal", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.7f, 0, 0, 0))));
        assertEquals(0.7f, MaterialSlotParameters.getScalar(target, 0, 0, Association.LAYER, "PulseAlpha", -1f), 1e-6f);

        driver.accept(event(Phase.DEACTIVATED, DRIVER_CLASS, template, Map.of()));
        assertFalse(MaterialSlotParameters.hasScalar(target, 0, 0, Association.LAYER, "PulseAlpha"));
        assertEquals(-1f, MaterialSlotParameters.getScalar(target, 0, 0, Association.LAYER, "PulseAlpha", -1f), 1e-6f);
    }

    @Test
    void clearResetsOnlyMatchingTargetAndPreservesOtherTargets() {
        Object targetA = "target-a";
        Object targetB = "target-b";
        MaterialSlotParameters.setScalar(targetA, 0, 0, Association.LAYER, "Intensity", 0.4f);
        MaterialSlotParameters.setScalar(targetA, 2, 1, Association.GLOBAL, "Contrast", 0.9f);
        MaterialSlotParameters.setVector4(targetA, 0, 0, Association.LAYER, "Tint", 1f, 0.5f, 0.25f, 1f);
        MaterialSlotParameters.setScalar(targetB, 0, 0, Association.LAYER, "Intensity", 0.75f);
        MaterialSlotParameters.setVector4(targetB, 0, 0, Association.LAYER, "Tint", 0.1f, 0.2f, 0.3f, 0.4f);

        MaterialSlotParameters.clearSlot(targetA, 2);
        assertFalse(MaterialSlotParameters.hasScalar(targetA, 2, 1, Association.GLOBAL, "Contrast"));
        assertTrue(MaterialSlotParameters.hasScalar(targetA, 0, 0, Association.LAYER, "Intensity"));

        MaterialSlotParameters.clear(targetA);
        assertTrue(MaterialSlotParameters.snapshotAllScalars(targetA).isEmpty());
        float[] out = new float[4];
        assertFalse(MaterialSlotParameters.getVector4(targetA, 0, 0, Association.LAYER, "Tint", out));

        assertEquals(0.75f, MaterialSlotParameters.getScalar(targetB, 0, 0, Association.LAYER, "Intensity", -1f), 1e-6f);
        assertTrue(MaterialSlotParameters.getVector4(targetB, 0, 0, Association.LAYER, "Tint", out));
        assertEquals(0.1f, out[0], 1e-6f);
        assertEquals(0.4f, out[3], 1e-6f);
    }

    @Test
    void caseInsensitiveLookupAndNonMatchingComponentsAreHandledSafely() {
        Object target = "mesh-target-filtering";
        var driver = NiagaraComponentMaterialDriver.builder(target)
                .requiredSourceClass("BP_MaterialScalarDriver")
                .build();

        JsonObject missingNameTemplate = JsonParser.parseString("""
                {
                  "SlotIndex": 3,
                  "ParamVal_Start": 0.5
                }
                """).getAsJsonObject();
        driver.accept(event(Phase.ACTIVATED, DRIVER_CLASS, missingNameTemplate, Map.of()));
        assertTrue(MaterialSlotParameters.snapshotAllScalars(target).isEmpty());

        JsonObject noneNameTemplate = JsonParser.parseString("""
                {
                  "ParameterName": "None",
                  "ParamVal_Start": 0.5
                }
                """).getAsJsonObject();
        driver.accept(event(Phase.ACTIVATED, DRIVER_CLASS, noneNameTemplate, Map.of()));
        assertTrue(MaterialSlotParameters.snapshotAllScalars(target).isEmpty());

        JsonObject validTemplate = JsonParser.parseString("""
                {
                  "paramName": "EmissiveScale",
                  "slotindex": 2,
                  "layerindex": 1,
                  "association": "EMaterialParameterAssociation::BlendParameter"
                }
                """).getAsJsonObject();
        driver.accept(event(Phase.ACTIVATED, "/TestPlugin/BP_OtherComponent.BP_OtherComponent_C", validTemplate, Map.of(
                "paramval_start", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.9f, 0, 0, 0))));
        assertTrue(MaterialSlotParameters.snapshotAllScalars(target).isEmpty());

        driver.accept(event(Phase.UPDATED, DRIVER_CLASS, validTemplate, Map.of(
                "paramval", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.42f, 0, 0, 0))));
        assertEquals(0.42f, MaterialSlotParameters.getScalar(target, 2, 1, Association.BLEND, "emissivescale", -1f), 1e-6f);
        assertEquals(Map.of("emissivescale", 0.42f),
                MaterialSlotParameters.snapshotScalars(target, 2, 1, Association.BLEND));
        assertEquals(Association.GLOBAL, Association.parse("EMaterialParameterAssociation::GlobalParameter", Association.LAYER));
        assertEquals(Association.BLEND, Association.parse("BLEND", Association.GLOBAL));
        assertEquals(Association.LAYER, Association.parse("unknown", Association.LAYER));
    }

    @Test
    void fourArgBindDefaultsAssociationToBlend() {
        Object target = "mesh-target-blend-bind";
        var driver = NiagaraComponentMaterialDriver.bind(target, 0, 0, Association.BLEND);

        JsonObject template = JsonParser.parseString("""
                {
                  "ParameterName": "TransitionAlpha",
                  "ParamVal_Start": 0.25,
                  "ParamVal_End": 0.95
                }
                """).getAsJsonObject();

        driver.accept(event(Phase.ACTIVATED, DRIVER_CLASS, template, Map.of()));
        assertEquals(0.25f, MaterialSlotParameters.getScalar(target, 0, 0, Association.BLEND, "TransitionAlpha", -1f), 1e-6f);
        assertFalse(MaterialSlotParameters.hasScalar(target, 0, 0, Association.LAYER, "TransitionAlpha"));

        driver.accept(event(Phase.UPDATED, DRIVER_CLASS, template, Map.of(
                "ParamVal", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.6f, 0, 0, 0))));
        assertEquals(0.6f, MaterialSlotParameters.getScalar(target, 0, 0, Association.BLEND, "TransitionAlpha", -1f), 1e-6f);

        driver.accept(event(Phase.DEACTIVATED, DRIVER_CLASS, template, Map.of()));
        assertEquals(0.95f, MaterialSlotParameters.getScalar(target, 0, 0, Association.BLEND, "TransitionAlpha", -1f), 1e-6f);
    }

    private static NiagaraComponentEvent event(Phase phase, String sourceClass, JsonObject template,
                                               Map<String, ComponentValue> properties) {
        var handle = new EffectHandle(Vec3.ZERO);
        var component = new SceneEffectComponent(
                new ComponentFactory.Context(null, handle.input(), true, Vec3.ZERO, NOOP_OWNER, handle),
                template);
        try {
            return new NiagaraComponentEvent(phase, handle, sourceClass, "/Test/NS_Driver.E0.Driver_0",
                    1, template, properties, component);
        } finally {
            component.close();
        }
    }
}
