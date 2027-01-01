package com.kltyton.lumenfx.client.compat.interop;

import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.field;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.method;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.type;

import com.kltyton.lumenfx.client.compat.interop.OptionalBinding.Access;
import java.util.UUID;
import net.minecraft.client.Minecraft;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;

/** Keep the selected texture as the material key. The original renderer still owns its emissive pass. */
public final class ModelTextures {
    private record Etf(Access variant, Access glow) {}
    private record Emf(Class<?> part, Access texture, Class<?> custom, Access name) {}
    private static final OptionalBinding<Etf> ETF = new OptionalBinding<>("etf", () -> {
        Class<?> api = type("traben.entity_texture_features.ETFApi");
        return new Etf(method(api, "getCurrentETFVariantTextureOfEntity", Entity.class, Identifier.class),
                method(api, "getCurrentETFEmissiveTextureOfEntityOrNull", Entity.class, Identifier.class));
    });
    private static final OptionalBinding<Emf> EMF = new OptionalBinding<>("emf", () -> {
        Class<?> part = type("traben.entity_model_features.models.parts.EMFModelPart");
        Class<?> custom = type("traben.entity_model_features.models.parts.EMFModelPartCustom");
        return new Emf(part, field(part, "textureOverride"), custom, field(custom, "id"));
    });

    private static final ThreadLocal<State> LOCAL = ThreadLocal.withInitial(State::new);
    private static final class State {
        boolean resolving;
        long frame;
        UUID owner;
        Identifier original;
        Identifier selected;
        Identifier glow;
    }

    private ModelTextures() {}

    /** Null suppresses material substitution, never the draw. Do not retain an entity or a level. */
    public static @Nullable Identifier base(int id, @Nullable UUID uuid, @Nullable Entity direct,
            Identifier texture, long frame) {
        Etf access = ETF.get();
        if (access == null) return texture;
        State state = LOCAL.get();
        if (state.resolving) return null;
        if (uuid != null && uuid.equals(state.owner) && frame == state.frame) {
            if (texture.equals(state.glow)) return null;
            if (texture.equals(state.original) || texture.equals(state.selected)) return state.selected;
        }
        Minecraft client = Minecraft.getInstance();
        if (client == null || !client.isSameThread()) return texture;
        Entity entity = direct != null ? direct : client.level == null ? null : client.level.getEntity(id);
        if (entity == null || (uuid != null && !uuid.equals(entity.getUUID()))) return texture;
        state.resolving = true;
        try {
            Identifier selected = (Identifier) access.variant.read(entity, texture);
            Identifier glow = (Identifier) access.glow.read(entity, texture);
            state.owner = entity.getUUID();
            state.frame = frame;
            state.original = texture;
            state.selected = selected == null ? texture : selected;
            state.glow = glow;
            return texture.equals(glow) ? null : state.selected;
        } catch (RuntimeException | LinkageError incompatible) {
            ETF.failed(incompatible);
            return texture;
        } finally {
            state.resolving = false;
        }
    }

    public static @Nullable Identifier override(Object modelPart) {
        Emf access = EMF.get();
        if (access == null || !access.part.isInstance(modelPart)) return null;
        try {
            return (Identifier) access.texture.read(modelPart);
        } catch (RuntimeException | LinkageError incompatible) {
            EMF.failed(incompatible);
            return null;
        }
    }

    public static @Nullable String partName(Object modelPart) {
        Emf access = EMF.get();
        if (access == null || !access.custom.isInstance(modelPart)) return null;
        try {
            return (String) access.name.read(modelPart);
        } catch (RuntimeException | LinkageError incompatible) {
            EMF.failed(incompatible);
            return null;
        }
    }
}
