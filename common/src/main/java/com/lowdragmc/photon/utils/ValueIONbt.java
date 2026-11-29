/* Photon by KilaBash (2025), CC BY-NC-SA 4.0. See licenses/photon/LICENSE. */
package com.lowdragmc.photon.utils;

import com.kltyton.lumenfx.host.valueio.LumenValueInput;
import com.kltyton.lumenfx.host.valueio.LumenValueOutput;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;

/** Tag-level bridges for PhotonValueSerializable values when embedded LDLib2 runtime is active. */
public final class ValueIONbt {
    private ValueIONbt() {
    }

    public static CompoundTag toTag(PhotonValueSerializable value, HolderLookup.Provider provider) {
        var output = LumenValueOutput.create();
        value.serialize(output);
        return output.buildResult();
    }

    public static void fromTag(PhotonValueSerializable value, HolderLookup.Provider provider, CompoundTag tag) {
        value.deserialize(LumenValueInput.of(tag));
    }
}
