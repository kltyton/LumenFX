package com.kltyton.lumenfx.client.scene.physics;

import com.kltyton.lumenfx.api.client.physics.NiagaraPhysicsField;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;

public final class NiagaraPhysicsFieldWorlds {
    private static final Map<ClientLevel, NiagaraPhysicsField> FIELDS = new ConcurrentHashMap<>();

    private NiagaraPhysicsFieldWorlds() { }

    public static void publish(ClientLevel level, @Nullable NiagaraPhysicsField field) {
        if (field == null) {
            FIELDS.remove(level);
            MinecraftPhysicsFieldBridge.remove(level);
        } else {
            FIELDS.put(level, field);
        }
    }

    public static @Nullable NiagaraPhysicsField snapshot(@Nullable ClientLevel level) {
        if (level == null) return null;
        NiagaraPhysicsField published = FIELDS.get(level);
        if (published != null) return published;
        return MinecraftPhysicsFieldBridge.snapshot(level);
    }

    public static void clear() {
        FIELDS.clear();
        MinecraftPhysicsFieldBridge.clear();
    }
}
