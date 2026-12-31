package com.kltyton.lumenfx.client.simulation.niagara;

import com.google.gson.JsonObject;
import com.kltyton.lumenfx.effect.niagara.NiagaraDefinition.Attribute;
import com.kltyton.lumenfx.effect.niagara.NiagaraParticleReadTypes;
import com.kltyton.lumenfx.effect.niagara.VectorProgram;
import com.kltyton.lumenfx.effect.niagara.VectorProgram.Instruction;
import com.kltyton.lumenfx.effect.niagara.VectorProgram.Opcode;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

final class NiagaraParticleReadTest {
    @Test
    void missingVelocityReturnsInvalidAndZeroEvenWithCurrentAndPreviousPosition() {
        check(false);
    }

    @Test
    void validVelocityUsesSourceIndexAndClearsInvalidLanes() {
        check(true);
    }

    private static void check(boolean hasVelocity) {
        var vmInterfaces = new NiagaraInterfaces();
        var source = new VectorDataSet(9, 0, 0);
        source.count(2);
        for (int c = 0; c < 9; c++) {
            source.floating(c, 0, c + 1f);
            source.floating(c, 1, c + 21f);
        }
        vmInterfaces.registerParticleEmitter("Source", new Reader(source, hasVelocity));
        var binding = new JsonObject();
        binding.addProperty("emitter", "Source");
        binding.addProperty("value_type", "Vector");
        binding.addProperty("attribute", "Velocity");
        var reader = new VectorProgram.External("Get Vector By Index", 1, 4, List.of(),
                null, false, false, false, "particle_read", "sourceReader", 0, true, binding, "");
        // 0..3 are temporary outputs, 4 keeps all lanes, 5..6 are the two index banks.
        byte[] keep = {-1, -1, -1, -1};
        var program = new VectorProgram(4, 4, 1, 5, 0, 32, false, 0, List.of(),
                keep, new int[]{0}, List.of(new VectorProgram.Input(0, 1, 0, false)),
                List.of(new VectorProgram.Output(0, 1, 0), new VectorProgram.Output(0, 0, 0),
                        new VectorProgram.Output(0, 0, 1), new VectorProgram.Output(0, 0, 2)),
                List.of(reader), List.of(
                        new Instruction(Opcode.EXTERNAL_FUNC_CALL, 1, 0, 0, new int[]{5, 0, 1, 2, 3}),
                        new Instruction(Opcode.ACQUIREINDEX, 1, 0, 0, new int[]{4}),
                        new Instruction(Opcode.OUTPUTDATA_INT32, 1, 0, 0, new int[]{0, 7}),
                        new Instruction(Opcode.OUTPUTDATA_FLOAT, 3, 0, 0, new int[]{1, 2, 3, 8, 9, 10})));
        var vm = new VectorMachine(program, vmInterfaces, "Reader");
        var input = new VectorDataSet(0, 1, 0);
        var output = new VectorDataSet(3, 1, 0);
        int[] indices = {1, -1, 0, 2, 1};
        input.count(indices.length);
        for (int row = 0; row < indices.length; row++) input.integer(0, row, indices[row]);
        vm.execute(indices.length, new VectorDataSet[]{input}, new VectorDataSet[]{output}, 0, keep);
        assertEquals(indices.length, output.count());
        for (int row = 0; row < indices.length; row++) {
            int index = indices[row];
            boolean valid = hasVelocity && index >= 0 && index < source.count();
            assertEquals(valid ? -1 : 0, output.integer(0, row));
            for (int c = 0; c < 3; c++)
                assertEquals(valid ? source.floating(c + 6, index) : 0f, output.floating(c, row));
        }
    }

    private record Reader(VectorDataSet source, boolean hasVelocity) implements NiagaraParticleReadSource {
        public VectorDataSet particleReadData(boolean previous) {
            if (previous) throw new AssertionError("Cross-emitter reads require the current source");
            return source;
        }
        public int[] particleReadIndex(boolean previous) { return new int[0]; }
        public int[] eventParticleReadIndex() { throw new AssertionError(); }
        public int spawnedParticleCount() { throw new AssertionError(); }
        public int spawnedParticleId(int index) { throw new AssertionError(); }
        public int spawnedParticleTag() { throw new AssertionError(); }
        public int frameSpawned(boolean previous) { throw new AssertionError(); }
        public boolean particleReadLocalSpace() { return false; }
        public String particleReadName() { return "Source"; }
        public int particleIndex(VectorDataSet data, int[] table, int id, int tag) { throw new AssertionError(); }
        public Attribute particleReadAttribute(String name, String type) {
            var layout = List.of(new Attribute("Position", 0, 0, 3, "/Script/Niagara.NiagaraPosition"),
                    new Attribute("Previous.Position", 0, 3, 3, "/Script/Niagara.NiagaraPosition"),
                    new Attribute("Velocity", 0, 6, 3, "/Script/CoreUObject.Vector3f"));
            return NiagaraParticleReadTypes.resolve(layout.subList(0, hasVelocity ? 3 : 2), name, type);
        }
    }
}
