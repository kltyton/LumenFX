package com.kltyton.lumenfx.client.graphics;

import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.fail;

class StencilVariantsTest {
    @Test
    void closesOnlyUnreleasedStencilVariantsOnceAfterTheHostPair() {
        var released = new ArrayList<Long>();
        var variants = new StencilVariants(1, 2, 3, 4);
        variants.observe(1);
        variants.observe(2);
        variants.finish(released::add);
        variants.finish(released::add);
        assertEquals(List.of(3L, 4L), released);
    }

    @Test
    void hostFixesMissingCallsAndUnknownSequencesAreUntouched() {
        for (long[] calls : new long[][]{{1, 2, 3, 4}, {4, 3, 2, 1}, {1, 2, 3}, {1, 2, 2}, {1, 2, 9}, {2}, {}}) {
            var variants = new StencilVariants(1, 2, 3, 4);
            for (long handle : calls) variants.observe(handle);
            variants.finish(h -> fail("unexpected destruction of " + h));
        }
    }

    @Test
    void doesNotDestroyNullOrAliasedHandles() {
        for (long[] pair : new long[][]{{0, 4}, {3, 0}, {1, 4}, {3, 2}, {3, 3}}) {
            var variants = new StencilVariants(1, 2, pair[0], pair[1]);
            variants.observe(1);
            variants.observe(2);
            variants.finish(h -> fail("unexpected destruction of " + h));
        }
    }
}
