/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.fx.timeline.property;

import com.kltyton.lumenfx.internal.photon.core.registry.annotation.LDLRegisterClient;
import com.lowdragmc.photon.client.fx.timeline.AnimatedProperty;
import com.lowdragmc.photon.client.fx.timeline.AnimatedPropertyType;
import com.lowdragmc.photon.client.gameobject.FXObject;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;

/**
 * The single registry singleton for {@code "config"} animatable properties. It exists only to
 * {@link #deserialize} a persisted config property back into a concrete {@link ConfigPropertyType}
 * (reconstructed from the stored {@code path}/{@code valueType}/{@code label}); the live editor builds
 * its own full-metadata instances via {@link ConfigPropertyType#discover}.
 */
public class ConfigPropertyTypeDispatcher implements AnimatedPropertyType {
    @LDLRegisterClient(name = "config", registry = "photon:animated_property")
    public static final ConfigPropertyTypeDispatcher INSTANCE = new ConfigPropertyTypeDispatcher();

    @Override
    public String name() {
        return "config";
    }

    @Override
    public int channelCount() {
        return 0;
    }

    @Override
    public String channelKey(int channel) {
        return "";
    }

    @Override
    public float[] capture(FXObject target) {
        return new float[0];
    }

    @Override
    public void apply(FXObject target, float[] values) {
    }

    @Override
    public AnimatedProperty deserialize(HolderLookup.Provider provider, CompoundTag tag) {
        var path = com.kltyton.lumenfx.host.LumenMcCompat.getStringOr(tag, "path", "");
        var valueType = ConfigValueType.valueOf(com.kltyton.lumenfx.host.LumenMcCompat.getStringOr(tag, "valueType", ""));
        var label = tag.contains("label") ? com.kltyton.lumenfx.host.LumenMcCompat.getStringOr(tag, "label", "") : path;
        if (valueType == ConfigValueType.COLOR) {
            return new ColorPropertyType(path, label).deserialize(provider, tag);
        }
        var type = new ConfigPropertyType(path, valueType, label);
        return type.deserialize(provider, tag);
    }
}
