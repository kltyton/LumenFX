package com.kltyton.lumenfx.client.simulation.niagara.component;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonParser;
import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxComponents;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentOwner;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.EffectComponent;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentEvent;
import com.kltyton.lumenfx.client.component.DynamicSceneEffectComponent;
import com.kltyton.lumenfx.client.component.SceneEffectComponent;
import com.kltyton.lumenfx.client.component.camera.CameraShakeSourceEffectComponent;
import com.kltyton.lumenfx.client.resource.niagara.renderer.ComponentRendererJson;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

final class NiagaraComponentRendererBridgeTest {
    private static final ComponentOwner NOOP_OWNER = new ComponentOwner() {
        @Override public boolean alive() { return true; }
        @Override public double time() { return 0.0; }
        @Override public void attach(EffectComponent component) { }
        @Override public void setLifeSpan(EffectComponent component, float seconds, Runnable expired) { }
        @Override public void destroy() { }
    };

    @Test
    void cameraShakeSourceComponentLoadsAndExposesStandardProperties() {
        var json = JsonParser.parseString("""
                {
                  "source_class": "/Script/Engine.CameraShakeSourceComponent",
                  "template_key": "/Test/NS_Shake.Minimal.CameraShakeSourceComponent_0",
                  "template": {
                    "Attenuation": "ECameraShakeAttenuation::Linear",
                    "InnerAttenuationRadius": 2500.0,
                    "OuterAttenuationRadius": 5000.0,
                    "CameraShake": "/Test/CS_Test.CS_Test_C",
                    "bAutoStart": true,
                    "camera_shake_source": {
                      "camera_shake_class": "/Test/CS_Test.CS_Test_C",
                      "attenuation": "Linear",
                      "inner_attenuation_radius": 2500.0,
                      "outer_attenuation_radius": 5000.0,
                      "auto_start": true,
                      "single_instance": false,
                      "root_shake_pattern": {
                        "pattern_class": "/Script/GameplayCameras.PerlinNoiseCameraShakePattern",
                        "Duration": 0.125,
                        "BlendInTime": 0.05,
                        "BlendOutTime": 0.05
                      }
                    }
                  },
                  "count_limit": 4,
                  "assign_by_particle_id": true,
                  "first_particle_frame_only": false,
                  "activate_only_new": true,
                  "enabled_attribute": "Particles.ComponentsEnabled",
                  "visibility_attribute": "Particles.VisibilityTag",
                  "visibility_tag": 0,
                  "bindings": []
                }
                """).getAsJsonObject();
        var settings = ComponentRendererJson.read(json, id -> null);
        assertNotNull(settings);
        assertNotNull(settings.preparedFactory());
        var handle = new EffectHandle(Vec3.ZERO);
        var component = settings.preparedFactory().create(
                new ComponentFactory.Context(null, handle.input(), false, Vec3.ZERO, NOOP_OWNER, handle));
        var shake = assertInstanceOf(CameraShakeSourceEffectComponent.class, component);
        assertEquals("/Test/CS_Test.CS_Test_C", shake.shakeClass());
        assertEquals("Linear", shake.attenuation());
        assertEquals(2500.0f, shake.innerAttenuationRadius(), 1e-4f);
        assertEquals(5000.0f, shake.outerAttenuationRadius(), 1e-4f);
        assertTrue(shake.autoStart());
        assertNotNull(shake.rootShakePattern());
        assertEquals(0.125, shake.rootShakePattern().get("Duration").getAsDouble(), 1e-6);
        assertEquals(0, VfxComponents.sceneOutputs("/Script/Engine.CameraShakeSourceComponent"));
        shake.close();
    }

    @Test
    void unregisteredCustomBlueprintComponentFallsBackToDynamicAndRespectsLateRegistration() {
        String customClass = "/TestPlugin/BP_GenericFloatDriver_BridgeTest.BP_GenericFloatDriver_BridgeTest_C";
        var json = JsonParser.parseString("""
                {
                  "source_class": "%s",
                  "template_key": "/Test/NS_Driver.E0.BP_GenericFloatDriver_0",
                  "template": {
                    "ParameterName": "GlowStrength",
                    "bVisible": false
                  },
                  "count_limit": 2,
                  "assign_by_particle_id": true,
                  "first_particle_frame_only": false,
                  "activate_only_new": true,
                  "enabled_attribute": "Particles.ComponentsEnabled",
                  "visibility_attribute": "Particles.VisibilityTag",
                  "visibility_tag": 0,
                  "bindings": [
                    {
                      "attribute": "Particles.DriverVal",
                      "source_type": "float",
                      "property": "ParamVal",
                      "property_type": "float",
                      "metadata_setter": null,
                      "setter_defaults": {}
                    },
                    {
                      "attribute": "Particles.Position",
                      "source_type": "position",
                      "property": "RelativeLocation",
                      "property_type": "float3",
                      "metadata_setter": null,
                      "setter_defaults": {}
                    }
                  ]
                }
                """.formatted(customClass)).getAsJsonObject();
        var settings = ComponentRendererJson.read(json, id -> null);
        assertNotNull(settings);
        assertNotNull(settings.preparedFactory());
        assertEquals(0, VfxComponents.sceneOutputs(customClass));

        var handle = new EffectHandle(Vec3.ZERO);
        var events = new ArrayList<NiagaraComponentEvent>();
        handle.setNiagaraComponentListener(events::add);

        var created = settings.preparedFactory().create(
                new ComponentFactory.Context(null, handle.input(), true, Vec3.ZERO, NOOP_OWNER, handle));
        var dynamic = assertInstanceOf(DynamicSceneEffectComponent.class, created);
        assertEquals(customClass, dynamic.sourceClass());
        assertEquals("GlowStrength", dynamic.template().get("ParameterName").getAsString());
        var paramProp = dynamic.property("ParamVal");
        assertNotNull(paramProp);
        assertEquals(ComponentValue.Kind.FLOAT, paramProp.type());
        paramProp.set(ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.75f, 0, 0, 0));
        assertEquals(0.75, dynamic.dynamicProperty("ParamVal").number(0), 1e-6);

        handle.publishNiagaraComponentEvent(new NiagaraComponentEvent(
                NiagaraComponentEvent.Phase.UPDATED, handle, customClass, settings.templateKey(),
                1, settings.template(), Map.of("ParamVal", ComponentValue.floating(ComponentValue.Kind.FLOAT, 0.75f, 0, 0, 0)),
                dynamic));
        assertEquals(1, events.size());
        assertEquals("GlowStrength", events.getFirst().templateString("ParameterName"));
        assertEquals(0.75, events.getFirst().numberProperty("ParamVal", -1.0), 1e-6);
        assertSame(handle, events.getFirst().host());
        dynamic.close();

        // Late host registration must take precedence over the deferred dynamic fallback and receive context.host().
        var seenHost = new AtomicReference<EffectHandle>();
        VfxComponents.register(customClass, (context, template) -> {
            seenHost.set(context.host());
            return new SceneEffectComponent(context, template);
        });
        var customCreated = settings.preparedFactory().create(
                new ComponentFactory.Context(null, handle.input(), true, Vec3.ZERO, NOOP_OWNER, handle));
        assertEquals(SceneEffectComponent.class, customCreated.getClass());
        assertSame(handle, seenHost.get());
        customCreated.close();
    }
}
