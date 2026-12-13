package com.kltyton.lumenfx.common.collision;

import org.jspecify.annotations.Nullable;

/**
 * Immutable snapshot of static and dynamic collision sources for one particle integration step.
 */
public final class CollisionContext {
    public static final EntityCollider[] NO_ENTITIES = new EntityCollider[0];
    public static final OrientedCollider[] NO_COLLIDERS = new OrientedCollider[0];
    public static final double MAX_TARGET_MOTION = 4.0;

    public static final class Stats {
        public long blockQueries;
        public long contacts;
    }

    public final @Nullable WorldBoxQuery blocks;
    public final int blockMask;
    public final @Nullable BlockSelectorFilter filter;
    public final EntityCollider[] entities;
    public final OrientedCollider[] colliders;
    public final @Nullable Stats stats;
    public final boolean sphericalBody3d;

    public CollisionContext(@Nullable WorldBoxQuery blocks, int blockMask, @Nullable BlockSelectorFilter filter,
                            EntityCollider[] entities, OrientedCollider[] colliders, @Nullable Stats stats) {
        this(blocks, blockMask, filter, entities, colliders, stats, true);
    }

    public CollisionContext(@Nullable WorldBoxQuery blocks, int blockMask, @Nullable BlockSelectorFilter filter,
                            EntityCollider[] entities, OrientedCollider[] colliders, @Nullable Stats stats,
                            boolean sphericalBody3d) {
        this.blocks = blocks;
        this.blockMask = blockMask;
        this.filter = filter;
        this.entities = entities != null ? entities : NO_ENTITIES;
        this.colliders = colliders != null ? colliders : NO_COLLIDERS;
        this.stats = stats;
        this.sphericalBody3d = sphericalBody3d;
    }
}
