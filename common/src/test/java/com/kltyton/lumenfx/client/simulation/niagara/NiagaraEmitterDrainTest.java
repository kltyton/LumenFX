package com.kltyton.lumenfx.client.simulation.niagara;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.api.client.component.NiagaraComponentControl;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentControl.Action;
import com.kltyton.lumenfx.api.client.component.NiagaraComponentControl.EmitterDrain;
import com.kltyton.lumenfx.effect.EffectDefinition;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition;
import com.kltyton.lumenfx.effect.niagara.VectorProgram;
import com.kltyton.lumenfx.effect.render.SpriteCoverage;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

final class NiagaraEmitterDrainTest {
    private static final String SIGNAL = "System.Faded";
    private static final String BOOL = "/Script/Niagara.NiagaraBool";
    private static final EmitterDrain DRAIN = new EmitterDrain("Persistent", SIGNAL);

    @Test
    void requestsKeepActivationOrderAndRejectNonSystemFields() {
        var control = new NiagaraComponentControl(true, NiagaraComponentControl.Pooling.AutoRelease);
        control.deactivate(DRAIN.sourceEmitter(), DRAIN.completionFlag());
        control.activate(true);
        control.deactivate();
        assertEquals(List.of(Action.ACTIVATE, DRAIN, Action.ACTIVATE_RESET, Action.DEACTIVATE), control.takeRequests());
        assertThrows(IllegalArgumentException.class, () -> control.deactivate("", SIGNAL));
        assertThrows(IllegalArgumentException.class, () -> control.deactivate("Persistent", "User.Faded"));
        assertTrue(control.takeRequests().isEmpty());
    }

    @Test
    void onlyAnInactiveSourceWithItsOwnFlagCanDrain() {
        var effect = effect(BOOL, true);
        try (var system = new NiagaraSystem(effect, 17L)) {
            var binding = system.bindDrain(DRAIN);
            assertNotNull(binding);
            var row = new VectorDataSet(0, 3, 0);
            assertFalse(binding.finished(effect.niagara(), 0, row));
            row.count(1);
            row.integer(2, 0, -1);
            assertFalse(binding.finished(effect.niagara(), 0, row));
            row.integer(1, 0, 1);
            assertTrue(binding.finished(effect.niagara(), 0, row));
            assertFalse(binding.finished(effect.niagara(), 1, row));
            assertFalse(binding.finished(effect(BOOL, true).niagara(), 0, row));
            row.integer(2, 0, 0);
            assertFalse(binding.finished(effect.niagara(), 0, row));
            assertNull(system.bindDrain(new EmitterDrain("renderer", SIGNAL)));
            assertNull(system.bindDrain(new EmitterDrain("Persistent", "System.Missing")));
        }
    }

    @Test
    void rejectNonBooleanOrUnwrittenSignals() {
        try (var integer = new NiagaraSystem(effect("/Script/Niagara.NiagaraInt32", true), 17L);
             var missing = new NiagaraSystem(effect(BOOL, false), 17L)) {
            assertNull(integer.bindDrain(DRAIN));
            assertNull(missing.bindDrain(DRAIN));
        }
    }

    private static EffectDefinition effect(String type, boolean writesSignal) {
        var particle = program(640, List.of());
        var emitter = new NiagaraDefinition.Emitter(
                "renderer", "Persistent", 0, false, new NiagaraDefinition.CpuSimulation(particle, particle),
                List.of(), List.of(), new SpriteCoverage(0, 0f, false), 1, 1, false, "", true, 0, List.of(), false, 16);
        var layout = List.of(
                new NiagaraDefinition.Variable("System.ExecutionState", 0, 0, 0, 1, 0, 0, NiagaraDefinition.EXECUTION_STATE_TYPE),
                new NiagaraDefinition.Variable("Persistent.ExecutionState", 0, 0, 1, 1, 0, 0, NiagaraDefinition.EXECUTION_STATE_TYPE),
                new NiagaraDefinition.Variable(SIGNAL, 0, 0, 2, 1, 0, 0, type));
        var update = program(32, writesSignal ? List.of(new VectorProgram.Output(0, 1, 2)) : List.of());
        var niagara = new NiagaraDefinition(program(32, List.of()), update, layout,
                List.of(), List.of(), List.of(), List.of(), 0, false, List.of(emitter));
        return new EffectDefinition(Map.of(), List.of(), niagara);
    }

    private static VectorProgram program(int bytes, List<VectorProgram.Output> outputs) {
        return new VectorProgram(0, outputs.size(), 1, 0, 0, bytes, false, 0,
                List.of(), new byte[bytes], new int[0], List.of(), outputs, List.of(), List.of());
    }
}
