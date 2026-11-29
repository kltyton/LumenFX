package com.kltyton.lumenfx.internal.photon.core.syncdata;

import com.kltyton.lumenfx.internal.photon.core.utils.PersistedParser;
import com.lowdragmc.photon.utils.PhotonValueSerializable;
import io.netty.buffer.ByteBuf;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.EndTag;
import net.minecraft.nbt.Tag;
import com.kltyton.lumenfx.host.valueio.LumenValueInput;
import com.kltyton.lumenfx.host.valueio.LumenValueOutput;
import org.jetbrains.annotations.NotNull;

public interface IPersistedSerializable extends PhotonValueSerializable {
    default void beforeSerialize() { }

    @Override
    default void serialize(@NotNull LumenValueOutput output) {
        PersistedParser.serialize(this, output);
    }

    @Override
    default void deserialize(@NotNull LumenValueInput input) {
        PersistedParser.deserialize(this, input);
    }

    default void writeToBuff(ByteBuf buf) {
        PersistedParser.writeBuff(buf, this);
    }

    default Tag serializeAdditionalNBT(HolderLookup.@NotNull Provider provider) {
        return EndTag.INSTANCE;
    }

    default void afterSerialize() { }

    default void beforeDeserialize() { }

    default void readFromBuff(ByteBuf buf) {
        PersistedParser.readBuff(buf, this);
    }

    default void deserializeAdditionalNBT(Tag tag, HolderLookup.@NotNull Provider provider) { }

    default void afterDeserialize() { }
}
