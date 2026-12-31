package com.kltyton.lumenfx.client.graphics;

import java.util.function.LongConsumer;

/** Recognizes only RenderPearl 26.3's two-handle destruction of a four-variant pipeline. */
public final class StencilVariants {
    public interface Owner {
        void lumenfx$trackStencilVariants();
    }

    private final long plain;
    private final long depth;
    private final long stencil;
    private final long depthStencil;
    private int observed;

    public StencilVariants(long plain, long depth, long stencil, long depthStencil) {
        this.plain = plain;
        this.depth = depth;
        this.stencil = stencil;
        this.depthStencil = depthStencil;
    }

    public void observe(long handle) {
        int flag = handle == plain ? 1 : handle == depth ? 2 : 0;
        // Any extra call (including a host fix), or a duplicate, invalidates the old pattern.
        observed = flag == 0 || (observed & flag) != 0 ? -1 : observed | flag;
    }

    public void finish(LongConsumer destroy) {
        boolean legacyPair = observed == 3;
        observed = -1;
        if (!legacyPair || plain == 0 || depth == 0 || stencil == 0 || depthStencil == 0
                || stencil == plain || stencil == depth || depthStencil == plain
                || depthStencil == depth || depthStencil == stencil) return;
        destroy.accept(stencil);
        destroy.accept(depthStencil);
    }
}
