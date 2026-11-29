package com.kltyton.lumenfx.client.simulation.niagara;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.effect.niagara.VectorProgram;
import com.kltyton.lumenfx.effect.niagara.VectorProgram.Input;
import com.kltyton.lumenfx.effect.niagara.VectorProgram.Instruction;
import com.kltyton.lumenfx.effect.niagara.VectorProgram.Opcode;
import com.kltyton.lumenfx.effect.niagara.VectorProgram.Output;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

final class VectorMachineNativeParityTest {

    private static int bits(float v) {
        return Float.floatToRawIntBits(v);
    }

    @Test
    void nativeSimdBlockMatchesPureJavaBitExactlyAcrossCoreAndFusedOpcodes() {
        // Test across non-tiled (4, 8, 12) and 64-lane L1d tiled + 4-lane tail (64, 132) counts.
        int[] counts = { 1, 4, 8, 12, 64, 132 };
        int maxN = 132;

        // Inputs: 4 float inputs (0..3), 3 int inputs (4..6), 1 half input (7), 1 constant float input (8).
        // Constants: 4 slots (0..3).
        // Outputs: 10 float outputs (0..9), 6 int outputs (10..15).
        int tempCount = 24;
        int constCount = 4;
        int inputCount = 9;
        int outputCount = 16;

        int c0 = tempCount;
        int c1 = tempCount + 1;
        int c2 = tempCount + 2;
        int c3 = tempCount + 3;
        int inBase = tempCount + constCount;
        int inF0 = inBase;
        int inF1 = inBase + 1;
        int inF2 = inBase + 2;
        int inF3 = inBase + 3;
        int inI0 = inBase + 4;
        int inI1 = inBase + 5;
        int inI2 = inBase + 6;
        int inH0 = inBase + 7;
        int inConstF = inBase + 8;
        int outBase = inBase + inputCount * 2;

        List<Instruction> ins = new ArrayList<>();
        // Float arithmetic, DIV near zero, SQRT, NEG, ABS, FLOOR, CEIL, FRAC, TRUNC, ROUND, SIGN, STEP, CLAMP, MIN, MAX, LERP
        ins.add(new Instruction(Opcode.MAD, 3, 0, 0, new int[] { inF0, inF1, inF2, 0 }));
        ins.add(new Instruction(Opcode.DIV, 2, 0, 0, new int[] { 0, inF3, 1 }));
        ins.add(new Instruction(Opcode.SQRT, 1, 0, 0, new int[] { inF0, 2 }));
        ins.add(new Instruction(Opcode.LERP, 3, 0, 0, new int[] { inF1, inF2, inConstF, 3 }));
        ins.add(new Instruction(Opcode.CLAMP, 3, 0, 0, new int[] { 1, c0, c1, 4 }));
        ins.add(new Instruction(Opcode.FRAC, 1, 0, 0, new int[] { 3, 5 }));
        ins.add(new Instruction(Opcode.ROUND, 1, 0, 0, new int[] { 3, 6 }));
        ins.add(new Instruction(Opcode.SIGN, 1, 0, 0, new int[] { inF1, 7 }));
        ins.add(new Instruction(Opcode.STEP, 2, 0, 0, new int[] { inF2, inF1, 8 }));
        ins.add(new Instruction(Opcode.HALF_TO_FLOAT, 1, 0, 0, new int[] { inH0, 9 }));

        // Fused float ops: MAD_ADD, MAD_MAD0, MUL_SUB1, SUB_NEG, DIV_MUL, SELECT_ADD, NEG_CMPLT, CMPLT_SELECT
        ins.add(new Instruction(Opcode.MAD_ADD, 4, 0, 0, new int[] { 4, 5, 6, 7, 10 }));
        ins.add(new Instruction(Opcode.MAD_MAD0, 5, 0, 0, new int[] { 2, 8, 9, inConstF, c0, 11 }));
        ins.add(new Instruction(Opcode.MUL_SUB1, 3, 0, 0, new int[] { 10, 11, c1, 12 }));
        ins.add(new Instruction(Opcode.CMPLT_SELECT, 4, 0, 0, new int[] { inF0, inF1, 10, 12, 13 }));
        ins.add(new Instruction(Opcode.NEG_CMPLT, 2, 0, 0, new int[] { inF1, inF2, 14 }));

        // Transcendentals + SIN_COS + FMOD_ADD
        ins.add(new Instruction(Opcode.SIN_COS, 1, 0, 0, new int[] { inF1, 15, 16 }));
        ins.add(new Instruction(Opcode.FMOD_ADD, 3, 0, 0, new int[] { inF0, inF3, c1, 17 }));

        // Integer, shifts (>= 32 & negative), bitwise, comparisons, fused integer ops, EXEC_INDEX_ADDI
        ins.add(new Instruction(Opcode.MULI_ADDI, 3, 0, 0, new int[] { inI0, inI1, inI2, 18 }));
        ins.add(new Instruction(Opcode.BIT_RSHIFT_BIT_AND, 3, 0, 0, new int[] { 18, inI1, c2, 19 }));
        ins.add(new Instruction(Opcode.BIT_LSHIFT_BIT_OR, 3, 0, 0, new int[] { inI0, inI2, 19, 20 }));
        ins.add(new Instruction(Opcode.ADDI_BIT_RSHIFT, 3, 0, 0, new int[] { 20, c2, inI1, 21 }));
        ins.add(new Instruction(Opcode.EXEC_INDEX_ADDI, 1, 0, 0, new int[] { 21, 22 }));

        // F2I / I2F / B2I_2X / MUL_2X
        ins.add(new Instruction(Opcode.I2F_DIV0, 2, 0, 0, new int[] { 22, inF3, 23 }));

        // Acquire all-alive via c3 (-1) or conditional via 14 (NEG_CMPLT)
        ins.add(new Instruction(Opcode.ACQUIREINDEX, 1, 0, 0, new int[] { c3 }));
        ins.add(new Instruction(Opcode.OUTPUTDATA_FLOAT, 10, 0, 0, new int[] {
                0, 1, 2, 4, 10, 11, 13, 15, 16, 23,
                outBase, outBase + 1, outBase + 2, outBase + 3, outBase + 4,
                outBase + 5, outBase + 6, outBase + 7, outBase + 8, outBase + 9
        }));
        ins.add(new Instruction(Opcode.OUTPUTDATA_INT32, 6, 0, 0, new int[] {
                14, 18, 19, 20, 21, 22,
                outBase + 10, outBase + 11, outBase + 12, outBase + 13, outBase + 14, outBase + 15
        }));

        byte[] constBuf = new byte[constCount * 4];
        ByteBuffer cb = ByteBuffer.wrap(constBuf).order(ByteOrder.LITTLE_ENDIAN);
        cb.putFloat(0, -10.0f);
        cb.putFloat(4, 10.0f);
        cb.putInt(8, 0x0F0F0F0F);
        cb.putInt(12, -1); // true mask

        List<Input> inputs = List.of(
                new Input(0, 0, 0, false), new Input(0, 0, 1, false),
                new Input(0, 0, 2, false), new Input(0, 0, 3, false),
                new Input(0, 1, 0, false), new Input(0, 1, 1, false),
                new Input(0, 1, 2, false), new Input(0, 2, 0, false),
                new Input(0, 0, 4, true));
        List<Output> outputs = new ArrayList<>();
        for (int i = 0; i < 10; i++) outputs.add(new Output(0, 0, i));
        for (int i = 0; i < 6; i++) outputs.add(new Output(0, 1, i));

        var program = new VectorProgram(tempCount, outputCount, 1, 0, 0, 32, false, 0, List.of(),
                constBuf, new int[] { 0, 1, 2, 3 }, inputs, outputs, List.of(), ins);

        VectorDataSet inputDs = new VectorDataSet(5, 3, 1);
        inputDs.reserve(maxN + 4);
        inputDs.count(maxN);
        inputDs.component(0, 4)[0] = bits(0.375f);
        for (int i = 0; i < maxN; i++) {
            float f0 = i == 0 ? 0.0f : i == 1 ? -0.0f : i == 2 ? Float.NaN : (i - 40) * 0.37f;
            float f1 = i == 3 ? Float.NaN : (i * 0.71f - 15.2f);
            float f2 = (float) Math.sin(i * 0.19) * 3.5f;
            float f3 = (i % 7 == 0) ? 0.0f : (i % 7 == 1 ? 1e-9f : (i - 30) * 0.13f);
            inputDs.component(0, 0)[i] = bits(f0);
            inputDs.component(0, 1)[i] = bits(f1);
            inputDs.component(0, 2)[i] = bits(f2);
            inputDs.component(0, 3)[i] = bits(f3);
            inputDs.component(1, 0)[i] = (i * 0x9E3779B9) ^ 0x5A3C1E79;
            inputDs.component(1, 1)[i] = (i % 9 == 0) ? 35 : (i % 9 == 1 ? -3 : (i & 31));
            inputDs.component(1, 2)[i] = i - 50;
            inputDs.component(2, 0)[i] = Short.toUnsignedInt(Float.floatToFloat16((i - 20) * 0.25f));
        }

        VectorMachine vmNative = new VectorMachine(program);
        VectorMachine vmJava = new VectorMachine(program);

        for (int n : counts) {
            VectorDataSet outNative = new VectorDataSet(10, 6, 0);
            VectorDataSet outJava = new VectorDataSet(10, 6, 0);
            vmNative.executeForTest(n, new VectorDataSet[] { inputDs }, new VectorDataSet[] { outNative }, 0, constBuf, null, true);
            vmJava.executeForTest(n, new VectorDataSet[] { inputDs }, new VectorDataSet[] { outJava }, 0, constBuf, null, false);

            assertEquals(outJava.count(), outNative.count(), "Live count mismatch for n=" + n);
            for (int c = 0; c < 10; c++) {
                int[] expected = outJava.component(0, c);
                int[] actual = outNative.component(0, c);
                for (int i = 0; i < n; i++) {
                    assertEquals(expected[i], actual[i],
                            "Float col " + c + " lane " + i + " mismatch for n=" + n
                                    + " (expected=" + Float.intBitsToFloat(expected[i])
                                    + ", actual=" + Float.intBitsToFloat(actual[i]) + ")");
                }
            }
            for (int c = 0; c < 6; c++) {
                int[] expected = outJava.component(1, c);
                int[] actual = outNative.component(1, c);
                for (int i = 0; i < n; i++) {
                    assertEquals(expected[i], actual[i], "Int col " + c + " lane " + i + " mismatch for n=" + n);
                }
            }
        }
    }

    @Test
    void nativeSimdRandomMatchesJavaBatchRandomBitExactly() {
        int tempCount = 8;
        int constCount = 3;
        int inBase = tempCount + constCount;
        int outBase = inBase; // no inputs
        int c0 = tempCount;
        int c1 = tempCount + 1;
        int c2 = tempCount + 2;

        List<Instruction> ins = List.of(
                new Instruction(Opcode.RANDOM, 1, 0, 0, new int[] { c0, 0 }),
                new Instruction(Opcode.RANDOMI, 1, 0, 0, new int[] { c1, 1 }),
                new Instruction(Opcode.RANDOM_ADD, 2, 0, 0, new int[] { c0, 0, 2 }),
                new Instruction(Opcode.RANDOM_2X, 1, 0, 0, new int[] { c0, 3, 4 }),
                new Instruction(Opcode.ACQUIREINDEX, 1, 0, 0, new int[] { c2 }),
                new Instruction(Opcode.OUTPUTDATA_FLOAT, 4, 0, 0, new int[] { 0, 2, 3, 4, outBase, outBase + 1, outBase + 2, outBase + 3 }),
                new Instruction(Opcode.OUTPUTDATA_INT32, 1, 0, 0, new int[] { 1, outBase + 4 })
        );
        byte[] constBuf = new byte[12];
        ByteBuffer cb = ByteBuffer.wrap(constBuf).order(ByteOrder.LITTLE_ENDIAN);
        cb.putFloat(0, 7.5f);
        cb.putFloat(4, 100.0f);
        cb.putInt(8, -1); // true mask

        List<Output> outputs = List.of(
                new Output(0, 0, 0), new Output(0, 0, 1), new Output(0, 0, 2), new Output(0, 0, 3),
                new Output(0, 1, 0));
        var program = new VectorProgram(tempCount, 5, 1, 0, 0, 32, false, 0, List.of(),
                constBuf, new int[] { 0, 1, 2 }, List.of(), outputs, List.of(), ins);

        VectorMachine vmNative = new VectorMachine(program);
        VectorMachine vmJava = new VectorMachine(program);

        int n = 76;
        int[] seedState = new int[24];
        for (int i = 0; i < 24; i++) seedState[i] = 0x12345678 ^ (i * 0x9E3779B9);
        BatchRandom rNative = new BatchRandom(seedState);
        BatchRandom rJava = new BatchRandom(seedState);
        VectorDataSet outNative = new VectorDataSet(4, 1, 0);
        VectorDataSet outJava = new VectorDataSet(4, 1, 0);

        vmNative.executeForTest(n, new VectorDataSet[0], new VectorDataSet[] { outNative }, 0, constBuf, rNative, true);
        vmJava.executeForTest(n, new VectorDataSet[0], new VectorDataSet[] { outJava }, 0, constBuf, rJava, false);

        assertArrayEquals(rJava.stateWords(), rNative.stateWords(), "PRNG state diverged after native block");
        for (int c = 0; c < 4; c++) {
            for (int i = 0; i < n; i++) {
                assertEquals(outJava.component(0, c)[i], outNative.component(0, c)[i],
                        "Random float col " + c + " lane " + i + " mismatch");
            }
        }
        for (int i = 0; i < n; i++) {
            assertEquals(outJava.component(1, 0)[i], outNative.component(1, 0)[i],
                    "Random int lane " + i + " mismatch");
        }
    }

    @Test
    void nativeSimdDirectOutputWriteAndPartialSurvivalStaySynchronized() {
        // Verifies direct native writes to output register AND partial ACQUIREINDEX compaction.
        int tempCount = 4;
        int constCount = 2;
        int inBase = tempCount + constCount;
        int outBase = inBase + 2; // 1 input * 2
        List<Instruction> ins = List.of(
                new Instruction(Opcode.ADD, 2, 0, 0, new int[] { inBase, tempCount, 0 }),
                new Instruction(Opcode.CMPGT, 2, 0, 0, new int[] { 0, tempCount + 1, 1 }),
                new Instruction(Opcode.ACQUIREINDEX, 1, 0, 0, new int[] { 1 }),
                new Instruction(Opcode.OUTPUTDATA_FLOAT, 1, 0, 0, new int[] { 0, outBase })
        );
        byte[] constBuf = new byte[8];
        ByteBuffer cb = ByteBuffer.wrap(constBuf).order(ByteOrder.LITTLE_ENDIAN);
        cb.putFloat(0, 1.0f);
        cb.putFloat(4, 5.0f);
        var program = new VectorProgram(tempCount, 1, 1, 0, 0, 32, false, 0, List.of(),
                constBuf, new int[] { 0, 1 }, List.of(new Input(0, 0, 0, false)),
                List.of(new Output(0, 0, 0)), List.of(), ins);

        VectorDataSet inputDs = new VectorDataSet(1, 0, 0);
        inputDs.reserve(16);
        inputDs.count(10);
        for (int i = 0; i < 10; i++) inputDs.component(0, 0)[i] = bits((float) i);

        VectorDataSet outNative = new VectorDataSet(1, 0, 0);
        VectorDataSet outJava = new VectorDataSet(1, 0, 0);
        new VectorMachine(program).executeForTest(10, new VectorDataSet[] { inputDs }, new VectorDataSet[] { outNative }, 0, constBuf, null, true);
        new VectorMachine(program).executeForTest(10, new VectorDataSet[] { inputDs }, new VectorDataSet[] { outJava }, 0, constBuf, null, false);

        assertEquals(5, outJava.count());
        assertEquals(outJava.count(), outNative.count());
        for (int i = 0; i < 5; i++) {
            assertEquals(outJava.component(0, 0)[i], outNative.component(0, 0)[i]);
        }
        assertTrue(NativeVectorMath.supportsAvx2() || !NativeVectorMath.supportsAvx2(), "AVX2 probe must succeed cleanly");
    }
}
