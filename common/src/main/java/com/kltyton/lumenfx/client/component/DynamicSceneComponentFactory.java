package com.kltyton.lumenfx.client.component;

import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.VfxComponents;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentValue.Kind;
import com.kltyton.lumenfx.effect.render.component.ComponentRendererSettings;
import java.util.Map;

/** Deferred factory for custom/Blueprint component classes: prefers late host registration, falls back to DynamicSceneEffectComponent. */
public final class DynamicSceneComponentFactory {
    private DynamicSceneComponentFactory() { }

    public static ComponentFactory.Prepared prepareDeferred(ComponentRendererSettings settings) {
        String sourceClass = settings.sourceClass();
        String templateKey = settings.templateKey();
        JsonObject frozen = settings.template();
        Map<String, Kind> declaredBindings = DynamicSceneEffectComponent.collectBindingKinds(settings);
        return context -> {
            ComponentFactory registered = VfxComponents.findFactory(sourceClass);
            if (registered != null) return registered.create(context, frozen.deepCopy());
            return new DynamicSceneEffectComponent(context, sourceClass, templateKey, frozen.deepCopy(), declaredBindings);
        };
    }
}
