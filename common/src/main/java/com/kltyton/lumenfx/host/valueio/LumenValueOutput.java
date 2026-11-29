package com.kltyton.lumenfx.host.valueio;

import com.mojang.serialization.Codec;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;

/** Cross-version CompoundTag-backed replacement for MC 26.x ValueOutput. */
public final class LumenValueOutput {
    private final CompoundTag tag;

    private LumenValueOutput(CompoundTag tag) {
        this.tag = tag;
    }

    public static LumenValueOutput create() {
        return new LumenValueOutput(new CompoundTag());
    }

    public CompoundTag buildResult() {
        return tag;
    }

    public void putString(String key, String value) {
        tag.putString(key, value);
    }

    public void putBoolean(String key, boolean value) {
        tag.putBoolean(key, value);
    }

    public <T> void store(String key, Codec<T> codec, T value) {
        codec.encodeStart(NbtOps.INSTANCE, value).result().ifPresent(encoded -> tag.put(key, encoded));
    }

    public ValueOutputList childrenList(String key) {
        ListTag list = new ListTag();
        tag.put(key, list);
        return new ValueOutputList(list);
    }

    public static final class ValueOutputList {
        private final ListTag list;

        private ValueOutputList(ListTag list) {
            this.list = list;
        }

        public LumenValueOutput addChild() {
            CompoundTag child = new CompoundTag();
            list.add(child);
            return new LumenValueOutput(child);
        }
    }
}
