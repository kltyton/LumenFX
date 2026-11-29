package com.kltyton.lumenfx.host.valueio;

import com.kltyton.lumenfx.host.LumenMcCompat;
import com.mojang.serialization.Codec;
import com.mojang.serialization.MapCodec;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.NbtOps;
import net.minecraft.nbt.Tag;

/** Cross-version CompoundTag-backed replacement for MC 26.x ValueInput. */
public final class LumenValueInput {
    private final CompoundTag tag;

    private LumenValueInput(CompoundTag tag) {
        this.tag = tag;
    }

    public static LumenValueInput of(CompoundTag tag) {
        return new LumenValueInput(tag == null ? new CompoundTag() : tag);
    }

    public CompoundTag rawTag() {
        return tag;
    }

    public Set<String> keySet() {
        return LumenMcCompat.keySet(tag);
    }

    public Optional<String> getString(String key) {
        if (!tag.contains(key)) return Optional.empty();
        Tag child = tag.get(key);
        if (child instanceof net.minecraft.nbt.StringTag s) {
            return Optional.of(LumenMcCompat.stringValue(s));
        }
        return Optional.empty();
    }

    public boolean getBooleanOr(String key, boolean fallback) {
        return LumenMcCompat.getBooleanOr(tag, key, fallback);
    }

    public <T> Optional<T> read(String key, Codec<T> codec) {
        Tag child = tag.get(key);
        if (child == null) return Optional.empty();
        return codec.parse(NbtOps.INSTANCE, child).result();
    }

    public <T> Optional<T> read(MapCodec<T> mapCodec) {
        return mapCodec.codec().parse(NbtOps.INSTANCE, tag).result();
    }

    public Optional<LumenValueInput> child(String key) {
        Tag raw = tag.get(key);
        if (raw instanceof CompoundTag compound) {
            return Optional.of(new LumenValueInput(compound));
        }
        return Optional.empty();
    }

    public List<LumenValueInput> childrenListOrEmpty(String key) {
        Tag raw = tag.get(key);
        if (!(raw instanceof ListTag list) || list.isEmpty()) {
            return List.of();
        }
        List<LumenValueInput> result = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            result.add(new LumenValueInput(LumenMcCompat.listCompoundOrEmpty(list, i)));
        }
        return result;
    }
}
