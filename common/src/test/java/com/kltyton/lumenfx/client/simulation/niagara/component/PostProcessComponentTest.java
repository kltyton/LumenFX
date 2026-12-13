package com.kltyton.lumenfx.client.simulation.niagara.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxComponents;
import com.kltyton.lumenfx.api.client.VfxPostProcesses;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentOwner;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.ComponentValue.Kind;
import com.kltyton.lumenfx.api.client.component.EffectComponent;
import com.kltyton.lumenfx.client.component.postprocess.PostProcessComponentFactory;
import com.kltyton.lumenfx.client.component.postprocess.PostProcessEffectComponent;
import java.util.Map;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

final class PostProcessComponentTest {
    private static final ComponentOwner NOOP_OWNER = new ComponentOwner() {
        @Override public boolean alive() { return true; }
        @Override public double time() { return 0.0; }
        @Override public void attach(EffectComponent component) { }
        @Override public void setLifeSpan(EffectComponent component, float seconds, Runnable expired) { }
        @Override public void destroy() { }
    };

    @AfterEach
    void tearDown() {
        VfxPostProcesses.clearAll();
    }

    @Test
    void factoryIsRegisteredForUnrealPostProcessComponentClass() {
        ComponentFactory factory = VfxComponents.findFactory("/Script/Engine.PostProcessComponent");
        assertNotNull(factory);
        assertInstanceOf(PostProcessComponentFactory.class, factory);
        assertEquals(0, VfxComponents.sceneOutputs("/Script/Engine.PostProcessComponent"));

        JsonObject template = JsonParser.parseString("{}").getAsJsonObject();
        var handle = new EffectHandle(Vec3.ZERO);
        var component = factory.prepare(template).create(
                new ComponentFactory.Context(null, handle.input(), true, Vec3.ZERO, NOOP_OWNER, handle));
        var postProcess = assertInstanceOf(PostProcessEffectComponent.class, component);
        assertEquals(0.0f, postProcess.priority(), 1e-6f);
        assertEquals(1.0f, postProcess.blendWeight(), 1e-6f);
        assertTrue(postProcess.enabled());
        assertTrue(postProcess.unbound());
        assertEquals(PostProcessEffectComponent.Settings.DEFAULT, postProcess.settings());
        postProcess.close();
    }

    @Test
    void templateParsesVector4XyzwAndRgbaSettingsAndDefaults() {
        var xyzw = createComponent("""
                {
                  "Priority": 5.5,
                  "BlendWeight": 0.75,
                  "bEnabled": true,
                  "bUnbound": false,
                  "Settings": {
                    "bOverride_ColorGamma": true,
                    "ColorGamma": { "X": 1.2, "Y": 0.9, "Z": 0.8, "W": 1.1 },
                    "bOverride_SceneFringeIntensity": true,
                    "SceneFringeIntensity": 2.5,
                    "bOverride_VignetteIntensity": true,
                    "VignetteIntensity": 0.9,
                    "bOverride_FilmGrainIntensity": true,
                    "FilmGrainIntensity": 0.35,
                    "bOverride_FilmGrainTexelSize": true,
                    "FilmGrainTexelSize": 2.0
                  }
                }
                """);
        assertEquals(5.5f, xyzw.priority(), 1e-6f);
        assertEquals(0.75f, xyzw.blendWeight(), 1e-6f);
        assertTrue(xyzw.enabled());
        assertFalse(xyzw.unbound());
        var settings = xyzw.settings();
        assertTrue(settings.overrideColorGamma());
        assertEquals(1.2f, settings.colorGammaR(), 1e-6f);
        assertEquals(0.9f, settings.colorGammaG(), 1e-6f);
        assertEquals(0.8f, settings.colorGammaB(), 1e-6f);
        assertEquals(1.1f, settings.colorGammaA(), 1e-6f);
        assertTrue(settings.overrideSceneFringeIntensity());
        assertEquals(2.5f, settings.sceneFringeIntensity(), 1e-6f);
        assertTrue(settings.overrideVignetteIntensity());
        assertEquals(0.9f, settings.vignetteIntensity(), 1e-6f);
        assertTrue(settings.overrideFilmGrainIntensity());
        assertEquals(0.35f, settings.filmGrainIntensity(), 1e-6f);
        assertTrue(settings.overrideFilmGrainTexelSize());
        assertEquals(2.0f, settings.filmGrainTexelSize(), 1e-6f);
        xyzw.close();

        var rgba = createComponent("""
                {
                  "Settings": {
                    "bOverride_ColorGamma": true,
                    "ColorGamma": { "R": 0.7, "G": 0.8, "B": 1.3, "A": 0.95 }
                  }
                }
                """);
        assertEquals(0.7f, rgba.settings().colorGammaR(), 1e-6f);
        assertEquals(0.8f, rgba.settings().colorGammaG(), 1e-6f);
        assertEquals(1.3f, rgba.settings().colorGammaB(), 1e-6f);
        assertEquals(0.95f, rgba.settings().colorGammaA(), 1e-6f);
        rgba.close();
    }

    @Test
    void blendWeightCurveUpdatesAndEnabledToggleDriveCurrentSampleLive() {
        var component = createComponent("""
                {
                  "Priority": 3.0,
                  "BlendWeight": 0.0,
                  "bEnabled": true,
                  "Settings": {
                    "bOverride_ColorGamma": true,
                    "ColorGamma": { "X": 2.0, "Y": 0.5, "Z": 0.0, "W": 1.5 },
                    "bOverride_SceneFringeIntensity": true,
                    "SceneFringeIntensity": 4.0,
                    "bOverride_VignetteIntensity": true,
                    "VignetteIntensity": 0.8,
                    "bOverride_FilmGrainIntensity": true,
                    "FilmGrainIntensity": 0.6,
                    "bOverride_FilmGrainTexelSize": true,
                    "FilmGrainTexelSize": 3.0
                  }
                }
                """);

        assertEquals(0, VfxPostProcesses.activeCount());
        assertEquals(VfxPostProcesses.Sample.IDENTITY, VfxPostProcesses.currentSample());

        component.activate(false);
        assertEquals(1, VfxPostProcesses.activeCount());
        var atZero = VfxPostProcesses.currentSample();
        assertEquals(0.0f, atZero.maxBlendWeight(), 1e-6f);
        assertEquals(3.0f, atZero.highestPriority(), 1e-6f);
        assertEquals(1.0f, atZero.colorGammaR(), 1e-6f);
        assertEquals(0.0f, atZero.sceneFringeIntensity(), 1e-6f);
        assertEquals(0.4f, atZero.vignetteIntensity(), 1e-6f);
        assertFalse(atZero.hasColorGammaOverride());
        assertFalse(atZero.hasSceneFringeOverride());
        assertFalse(atZero.hasVignetteOverride());

        // Direct property curve binding updates live weight.
        var blendProp = component.property("BlendWeight");
        assertNotNull(blendProp);
        assertEquals(Kind.FLOAT, blendProp.type());
        blendProp.set(ComponentValue.floating(Kind.FLOAT, 0.5f, 0, 0, 0));

        var atHalf = VfxPostProcesses.currentSample();
        assertEquals(1, atHalf.activeCount());
        assertEquals(0.5f, atHalf.maxBlendWeight(), 1e-6f);
        assertEquals(1.5f, atHalf.colorGammaR(), 1e-6f);
        assertEquals(0.75f, atHalf.colorGammaG(), 1e-6f);
        assertEquals(0.5f, atHalf.colorGammaB(), 1e-6f);
        assertEquals(1.25f, atHalf.colorGammaA(), 1e-6f);
        assertEquals(2.0f, atHalf.sceneFringeIntensity(), 1e-6f);
        assertEquals(0.6f, atHalf.vignetteIntensity(), 1e-6f);
        assertEquals(0.3f, atHalf.filmGrainIntensity(), 1e-6f);
        assertEquals(2.0f, atHalf.filmGrainTexelSize(), 1e-6f);
        assertTrue(atHalf.hasColorGammaOverride());
        assertTrue(atHalf.hasSceneFringeOverride());
        assertTrue(atHalf.hasVignetteOverride());

        // Setter updates and clamps weight > 1.0 to 1.0.
        var setBlendWeight = component.setter("SetBlendWeight");
        assertNotNull(setBlendWeight);
        setBlendWeight.invoke(ComponentValue.floating(Kind.FLOAT, 1.8f, 0, 0, 0), Map.of());
        var atFull = VfxPostProcesses.currentSample();
        assertEquals(1.0f, atFull.maxBlendWeight(), 1e-6f);
        assertEquals(2.0f, atFull.colorGammaR(), 1e-6f);
        assertEquals(4.0f, atFull.sceneFringeIntensity(), 1e-6f);
        assertEquals(0.8f, atFull.vignetteIntensity(), 1e-6f);
        assertEquals(0.6f, atFull.filmGrainIntensity(), 1e-6f);
        assertEquals(3.0f, atFull.filmGrainTexelSize(), 1e-6f);

        // Disabling removes from active blending; re-enabling restores immediately.
        var setEnabled = component.setter("SetEnabled");
        assertNotNull(setEnabled);
        setEnabled.invoke(ComponentValue.bool(false), Map.of());
        assertEquals(0, VfxPostProcesses.activeCount());
        assertEquals(VfxPostProcesses.Sample.IDENTITY, VfxPostProcesses.currentSample());

        setEnabled.invoke(ComponentValue.bool(true), Map.of());
        assertEquals(1, VfxPostProcesses.activeCount());
        assertEquals(4.0f, VfxPostProcesses.currentSample().sceneFringeIntensity(), 1e-6f);

        component.close();
    }

    @Test
    void ascendingPriorityOrderBlendsHigherPriorityOnTopAndReordersOnPriorityChange() {
        var low = createComponent("""
                {
                  "Priority": 1.0,
                  "BlendWeight": 1.0,
                  "Settings": {
                    "bOverride_VignetteIntensity": true,
                    "VignetteIntensity": 0.8,
                    "bOverride_SceneFringeIntensity": true,
                    "SceneFringeIntensity": 2.0
                  }
                }
                """);
        var high = createComponent("""
                {
                  "Priority": 10.0,
                  "BlendWeight": 0.5,
                  "Settings": {
                    "bOverride_VignetteIntensity": true,
                    "VignetteIntensity": 0.0,
                    "bOverride_SceneFringeIntensity": true,
                    "SceneFringeIntensity": 6.0
                  }
                }
                """);

        // Activate high first, then low: evaluation must still sort ascending by priority (low -> high).
        high.activate(false);
        low.activate(false);

        var ordered = VfxPostProcesses.currentSample();
        assertEquals(2, ordered.activeCount());
        assertEquals(1.0f, ordered.maxBlendWeight(), 1e-6f);
        assertEquals(10.0f, ordered.highestPriority(), 1e-6f);
        // Low (w=1.0) sets vignette=0.8, fringe=2.0; then High (w=0.5) lerps to 0.0 -> 0.4 and to 6.0 -> 4.0.
        assertEquals(0.4f, ordered.vignetteIntensity(), 1e-6f);
        assertEquals(4.0f, ordered.sceneFringeIntensity(), 1e-6f);

        // Raise low's priority above high -> high (w=0.5) runs first, then low (w=1.0) overrides completely.
        var setPriority = low.setter("SetPriority");
        assertNotNull(setPriority);
        setPriority.invoke(ComponentValue.floating(Kind.FLOAT, 20.0f, 0, 0, 0), Map.of());

        var flipped = VfxPostProcesses.currentSample();
        assertEquals(20.0f, flipped.highestPriority(), 1e-6f);
        assertEquals(0.8f, flipped.vignetteIntensity(), 1e-6f);
        assertEquals(2.0f, flipped.sceneFringeIntensity(), 1e-6f);

        low.close();
        high.close();
    }

    @Test
    void deactivateCloseAndClearAllCleanUpActiveState() {
        var first = createComponent("""
                {
                  "Priority": 2.0,
                  "BlendWeight": 1.0,
                  "Settings": {
                    "bOverride_SceneFringeIntensity": true,
                    "SceneFringeIntensity": 3.0
                  }
                }
                """);
        var second = createComponent("""
                {
                  "Priority": 5.0,
                  "BlendWeight": 1.0,
                  "Settings": {
                    "bOverride_VignetteIntensity": true,
                    "VignetteIntensity": 0.9
                  }
                }
                """);

        first.activate(false);
        assertEquals(1, VfxPostProcesses.activeCount());
        assertEquals(3.0f, VfxPostProcesses.currentSample().sceneFringeIntensity(), 1e-6f);

        first.deactivate();
        assertEquals(0, VfxPostProcesses.activeCount());
        assertEquals(VfxPostProcesses.Sample.IDENTITY, VfxPostProcesses.currentSample());

        first.activate(false);
        second.activate(false);
        assertEquals(2, VfxPostProcesses.activeCount());

        second.close();
        assertEquals(1, VfxPostProcesses.activeCount());
        assertEquals(2.0f, VfxPostProcesses.currentSample().highestPriority(), 1e-6f);
        assertFalse(VfxPostProcesses.currentSample().hasVignetteOverride());

        VfxPostProcesses.clearAll();
        assertEquals(0, VfxPostProcesses.activeCount());
        assertEquals(VfxPostProcesses.Sample.IDENTITY, VfxPostProcesses.currentSample());

        first.close();
    }

    private static PostProcessEffectComponent createComponent(String templateJson) {
        JsonObject template = JsonParser.parseString(templateJson).getAsJsonObject();
        var handle = new EffectHandle(Vec3.ZERO);
        return new PostProcessEffectComponent(
                new ComponentFactory.Context(null, handle.input(), true, Vec3.ZERO, NOOP_OWNER, handle),
                template);
    }
}
