/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.client.gameobject.emitter.data;

import com.kltyton.lumenfx.internal.photon.core.syncdata.IPersistedSerializable;
import lombok.Getter;
import lombok.Setter;
import com.kltyton.lumenfx.host.valueio.LumenValueInput;
import com.kltyton.lumenfx.host.valueio.LumenValueOutput;
import org.jetbrains.annotations.NotNull;

public class ToggleGroup implements IPersistedSerializable {
    @Getter
    @Setter
    protected boolean enable;

    public boolean skipDisableSerialize() {
        return true;
    }

    @Override
    public void serialize(@NotNull LumenValueOutput output) {
        output.putBoolean("_enable", isEnable());
        if (isEnable() || !skipDisableSerialize()) {
            IPersistedSerializable.super.serialize(output);
        }
    }

    @Override
    public void deserialize(@NotNull LumenValueInput input) {
        setEnable(input.getBooleanOr("_enable", false));
        if (isEnable() || !skipDisableSerialize()) {
            IPersistedSerializable.super.deserialize(input);
        }
    }
}
