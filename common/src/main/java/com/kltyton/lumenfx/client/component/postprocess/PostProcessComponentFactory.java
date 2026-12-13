package com.kltyton.lumenfx.client.component.postprocess;

import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.EffectComponent;

/** Creates pooled PostProcessComponent instances from their exported Unreal template. */
public final class PostProcessComponentFactory implements ComponentFactory {
    @Override
    public EffectComponent create(Context context, JsonObject template) {
        return prepare(template).create(context);
    }

    @Override
    public Prepared prepare(JsonObject template) {
        return PostProcessEffectComponent.prepare(template);
    }
}
