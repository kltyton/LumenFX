package com.kltyton.lumenfx.client.simulation.budget;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.kltyton.lumenfx.gpu.memory.LumenGpuMemoryTracker;
import org.junit.jupiter.api.Test;

final class PhysicsPressureTest {
    @Test
    void shortSpikesDoNotChangeTopologyOrCauseOscillation() {
        var budget = new LumenGlobalFxBudget(LumenGpuMemoryTracker.INSTANCE, 65536, 3.5f, 4f);
        budget.updatePhysicsPressure(1.5f, 0, true);
        budget.updatePhysicsPressure(1.2f, 490_000_000L, true);
        assertEquals(1f, budget.physicsBirthScale());
        budget.updatePhysicsPressure(1.2f, 500_000_000L, true);
        assertEquals(0.875f, budget.physicsBirthScale());
        budget.updatePhysicsPressure(0.2f, 600_000_000L, true);
        budget.updatePhysicsPressure(0.9f, 2_500_000_000L, true);
        budget.updatePhysicsPressure(0.2f, 3_000_000_000L, true);
        budget.updatePhysicsPressure(0.2f, 4_999_999_999L, true);
        assertEquals(0.875f, budget.physicsBirthScale());
        budget.updatePhysicsPressure(0.2f, 5_000_000_000L, true);
        assertEquals(1f, budget.physicsBirthScale());
        for (int i = 6; i < 20; i++) budget.updatePhysicsPressure(2f, i * 1_000_000_000L, true);
        assertEquals(0.25f, budget.physicsBirthScale());
        budget.updatePhysicsPressure(2f, 21_000_000_000L, false);
        assertEquals(1f, budget.physicsBirthScale());
    }
}
