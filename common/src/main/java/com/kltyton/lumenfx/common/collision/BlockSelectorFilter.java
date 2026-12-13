package com.kltyton.lumenfx.common.collision;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.Identifier;
import net.minecraft.tags.TagKey;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import org.jspecify.annotations.Nullable;

/**
 * Block allow/deny selector matching Minecraft block IDs and {@code #tag} expressions.
 */
public final class BlockSelectorFilter {
    private static final AtomicInteger TAG_GENERATION = new AtomicInteger(1);

    private final Set<Identifier> includeIds;
    private final List<TagKey<Block>> includeTags;
    private final Set<Identifier> excludeIds;
    private final List<TagKey<Block>> excludeTags;

    private BlockSelectorFilter(Set<Identifier> includeIds, List<TagKey<Block>> includeTags,
                                Set<Identifier> excludeIds, List<TagKey<Block>> excludeTags) {
        this.includeIds = includeIds;
        this.includeTags = includeTags;
        this.excludeIds = excludeIds;
        this.excludeTags = excludeTags;
    }

    public static @Nullable BlockSelectorFilter of(@Nullable List<String> selectors, @Nullable List<String> exclude) {
        boolean hasInclude = selectors != null && !selectors.isEmpty();
        boolean hasExclude = exclude != null && !exclude.isEmpty();
        if (!hasInclude && !hasExclude) return null;

        Set<Identifier> incIds = new HashSet<>();
        java.util.ArrayList<TagKey<Block>> incTags = new java.util.ArrayList<>();
        if (hasInclude) parseEntries(selectors, incIds, incTags);

        Set<Identifier> excIds = new HashSet<>();
        java.util.ArrayList<TagKey<Block>> excTags = new java.util.ArrayList<>();
        if (hasExclude) parseEntries(exclude, excIds, excTags);

        return new BlockSelectorFilter(Set.copyOf(incIds), List.copyOf(incTags),
                Set.copyOf(excIds), List.copyOf(excTags));
    }

    private static void parseEntries(List<String> entries, Set<Identifier> ids, List<TagKey<Block>> tags) {
        for (String raw : entries) {
            if (raw == null || raw.isBlank()) continue;
            String trimmed = raw.trim();
            if (trimmed.startsWith("#")) {
                Identifier tagId = Identifier.tryParse(trimmed.substring(1));
                if (tagId != null) tags.add(TagKey.create(Registries.BLOCK, tagId));
            } else {
                Identifier blockId = Identifier.tryParse(trimmed);
                if (blockId != null) ids.add(blockId);
            }
        }
    }

    public boolean matches(BlockState state) {
        Identifier key = BuiltInRegistries.BLOCK.getKey(state.getBlock());
        if (!includeIds.isEmpty() || !includeTags.isEmpty()) {
            boolean ok = includeIds.contains(key);
            if (!ok) {
                for (TagKey<Block> tag : includeTags) {
                    if (state.is(tag)) {
                        ok = true;
                        break;
                    }
                }
            }
            if (!ok) return false;
        }
        if (excludeIds.contains(key)) return false;
        for (TagKey<Block> tag : excludeTags) {
            if (state.is(tag)) return false;
        }
        return true;
    }

    public static int tagGeneration() {
        return TAG_GENERATION.get();
    }

    public static void tagsChanged() {
        TAG_GENERATION.incrementAndGet();
    }
}
