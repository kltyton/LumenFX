package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.client.render.gpu.fragment.FragmentKernels;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class FragmentStepPlanTest {
    @Test void freeBodiesStayOnOneDispatchAndLinkedBodiesBoundTheStep() {
        assertEquals(1, GpuFragments.substeps(1f / 30, false));
        assertEquals(1, GpuFragments.substeps(1f / 120, true));
        assertEquals(2, GpuFragments.substeps(1f / 60, true));
        assertEquals(3, GpuFragments.substeps(1f / 45, true));
        assertEquals(4, GpuFragments.substeps(1f / 30, true));
        for (int hz = 30; hz <= 480; hz++) {
            float dt = 1f / hz;
            int count = GpuFragments.substeps(dt, true);
            assertTrue(count >= 1 && count <= 4 && dt / count <= 1f / 120);
            assertEquals(dt, dt / count * count, Math.ulp(dt));
        }
    }

    @Test void invalidIntervalsCannotBypassTheStepBudget() {
        for (float dt : new float[]{0, -1, Math.nextUp(1f / 30), Float.POSITIVE_INFINITY, Float.NaN}) {
            assertThrows(IllegalArgumentException.class, () -> GpuFragments.substeps(dt, false));
            assertThrows(IllegalArgumentException.class, () -> GpuFragments.substeps(dt, true));
        }
    }

    @Test void everyContactAndForestVoteFitsInOneWorkgroup() {
        assertEquals(64, FragmentKernels.GROUP);
        assertTrue(ConvexFracture.MAX_BODIES <= FragmentKernels.GROUP);
    }
}
