import com.google.gson.JsonObject;
import com.kltyton.lumenfx.api.client.VfxComponents;
import com.kltyton.lumenfx.api.client.component.ComponentFactory;
import com.kltyton.lumenfx.api.client.component.ComponentValue;
import com.kltyton.lumenfx.api.client.component.EffectComponent;

/** Client-thread owner of one exported post-process component. Close when the shot or world ends. */
public final class GraphPostProcess implements AutoCloseable {
    private final EffectComponent component;

    public static ComponentFactory.Prepared prepare(JsonObject template) {
        return VfxComponents.factory("/Script/Engine.PostProcessComponent").prepare(template);
    }

    public GraphPostProcess(ComponentFactory.Prepared prepared, ComponentFactory.Context context) {
        component = prepared.create(context);
        try {
            component.activate(true);
        } catch (RuntimeException | Error ex) {
            component.close();
            throw ex;
        }
    }

    public void weight(float value) {
        if (!(value >= 0 && value <= 1)) throw new IllegalArgumentException("Expected weight from 0 to 1");
        var property = component.property("BlendWeight");
        if (property == null) throw new IllegalStateException("Missing blend weight");
        property.set(ComponentValue.floating(ComponentValue.Kind.FLOAT, value, 0, 0, 0));
    }

    @Override
    public void close() {
        component.close();
    }
}
