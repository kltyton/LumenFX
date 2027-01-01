package com.kltyton.lumenfx.api.client.physics;

/**
 * Explicit opt-in to share an authored interaction group across effect instances
 * in one submission. Use the same object on participants. Numeric group ids alone
 * never cross effect boundaries. No world, pose or renderer is retained here.
 */
public final class ParticleDomain {
    private final int group;

    public ParticleDomain(int group) {
        if (group < 1 || group > 65535) throw new IllegalArgumentException("Invalid interaction group");
        this.group = group;
    }

    public int group() { return group; }
}
