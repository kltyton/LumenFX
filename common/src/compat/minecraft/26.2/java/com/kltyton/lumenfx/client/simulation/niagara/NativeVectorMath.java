package com.kltyton.lumenfx.client.simulation.niagara;

import com.kltyton.lumenfx.effect.niagara.VectorProgram.Opcode;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.Library;
import org.lwjgl.system.SharedLibrary;

/** Platform intrinsic functions and SIMD VectorVM block execution over four/eight-lane batches. */
public final class NativeVectorMath {
    static final int INSTR_WORDS = 8;

    private static final SharedLibrary LIBRARY = Library.loadNative(NativeVectorMath.class, "lumenfx", "lumenfx_math", true);
    static {
        String path = LIBRARY.getPath();
        if (path == null) throw new UnsatisfiedLinkError("LumenFX math library has no loadable filesystem path");
        System.load(path);
    }

    private NativeVectorMath() { }
    public static long initialize() { return LIBRARY.address(); }

    public static native boolean supportsAvx2();

    static native void evaluate(int operation, int groups, int[] left, int leftOffset, int leftStride,
                                int[] right, int rightOffset, int rightStride, int[] destination);
    static native void evaluateSinCos(int groups, int[] input, int inputOffset, int inputStride,
                                      int[] sine, int[] cosine);

    static native void executeBlock(int[] slab, int[] regOffsets, int[] regStrides,
                                    int[] bytecode, int instrCount, int padded, int execBase,
                                    boolean usesRandom, int @Nullable [] randomWords);

    /** Maps a VectorProgram.Opcode to its stable native SIMD opcode ID, or -1 if handled in Java. */
    static int nativeOpcode(Opcode opcode) {
        return switch (opcode) {
            case ADD -> 0;
            case SUB -> 1;
            case MUL -> 2;
            case DIV -> 3;
            case MAD, MUL_ADD -> 4;
            case LERP -> 5;
            case RCP -> 6;
            case RSQ -> 7;
            case SQRT -> 8;
            case NEG -> 9;
            case ABS -> 10;
            case FLOOR -> 11;
            case CLAMP -> 12;
            case MIN -> 13;
            case MAX -> 14;
            case POW -> 15;
            case EXP -> 16;
            case EXP2 -> 17;
            case LOG -> 18;
            case LOG2 -> 19;
            case SIN -> 20;
            case COS -> 21;
            case TAN -> 22;
            case ASIN -> 23;
            case ACOS -> 24;
            case ATAN -> 25;
            case ATAN2 -> 26;
            case CEIL -> 27;
            case FMOD -> 28;
            case FRAC -> 29;
            case TRUNC -> 30;
            case ROUND -> 31;
            case SIGN -> 32;
            case STEP -> 33;
            case SIN_COS -> 34;
            case RANDOM -> 35;
            case RANDOMI -> 36;
            case RANDOM_ADD -> 37;
            case RANDOM_2X -> 38;
            case NOISE, NOISE2D, NOISE3D -> 39;
            case CMPLT -> 40;
            case CMPLE -> 41;
            case CMPGT -> 42;
            case CMPGE -> 43;
            case CMPEQ -> 44;
            case CMPNEQ -> 45;
            case SELECT -> 46;
            case ADDI -> 47;
            case SUBI -> 48;
            case MULI -> 49;
            case DIVI -> 50;
            case CLAMPI -> 51;
            case MINI -> 52;
            case MAXI -> 53;
            case ABSI -> 54;
            case NEGI -> 55;
            case SIGNI -> 56;
            case CMPLTI -> 57;
            case CMPLEI -> 58;
            case CMPGTI -> 59;
            case CMPGEI -> 60;
            case CMPEQI -> 61;
            case CMPNEQI -> 62;
            case BIT_AND, LOGIC_AND -> 63;
            case BIT_OR, LOGIC_OR -> 64;
            case BIT_XOR, LOGIC_XOR -> 65;
            case BIT_NOT, LOGIC_NOT -> 66;
            case BIT_LSHIFT -> 67;
            case BIT_RSHIFT -> 68;
            case F2I -> 69;
            case I2F -> 70;
            case B2I -> 71;
            case B2F -> 72;
            case I2B -> 73;
            case F2B -> 74;
            case FASI, IASF -> 75;
            case HALF_TO_FLOAT -> 76;
            case EXEC_INDEX -> 77;
            case EXEC_INDEXF -> 78;
            case EXEC_INDEX_ADDI -> 79;
            case CMPLT_SELECT -> 80;
            case CMPLE_SELECT -> 81;
            case CMPEQ_SELECT -> 82;
            case CMPLTI_SELECT -> 83;
            case CMPLEI_SELECT -> 84;
            case CMPEQI_SELECT -> 85;
            case CMPLT_LOGIC_AND -> 86;
            case CMPLE_LOGIC_AND -> 87;
            case CMPGT_LOGIC_AND -> 88;
            case CMPGE_LOGIC_AND -> 89;
            case CMPEQ_LOGIC_AND -> 90;
            case CMPNE_LOGIC_AND -> 91;
            case CMPLTI_LOGIC_AND -> 92;
            case CMPLEI_LOGIC_AND -> 93;
            case CMPGTI_LOGIC_AND -> 94;
            case CMPGEI_LOGIC_AND -> 95;
            case CMPEQI_LOGIC_AND -> 96;
            case CMPNEI_LOGIC_AND -> 97;
            case CMPLT_LOGIC_OR -> 98;
            case CMPLE_LOGIC_OR -> 99;
            case CMPGT_LOGIC_OR -> 100;
            case CMPGE_LOGIC_OR -> 101;
            case CMPEQ_LOGIC_OR -> 102;
            case CMPNE_LOGIC_OR -> 103;
            case CMPLTI_LOGIC_OR -> 104;
            case CMPLEI_LOGIC_OR -> 105;
            case CMPGTI_LOGIC_OR -> 106;
            case CMPGEI_LOGIC_OR -> 107;
            case CMPEQI_LOGIC_OR -> 108;
            case CMPNEI_LOGIC_OR -> 109;
            case MAD_ADD -> 110;
            case MAD_SUB0 -> 111;
            case MAD_SUB1 -> 112;
            case MAD_MUL -> 113;
            case MAD_SQRT -> 114;
            case MAD_MAD0 -> 115;
            case MAD_MAD1 -> 116;
            case MUL_MAD0 -> 117;
            case MUL_MAD1 -> 118;
            case MUL_SUB0 -> 119;
            case MUL_SUB1 -> 120;
            case MUL_MUL -> 121;
            case MUL_MAX -> 122;
            case MUL_2X -> 123;
            case ADD_MAD1 -> 124;
            case ADD_ADD -> 125;
            case SUB_CMPLT1 -> 126;
            case SUB_MUL -> 127;
            case SUB_NEG -> 128;
            case DIV_MAD0 -> 129;
            case DIV_MUL -> 130;
            case MULI_ADDI -> 131;
            case ADDI_BIT_RSHIFT -> 132;
            case ADDI_MULI -> 133;
            case B2I_2X -> 134;
            case I2F_DIV0 -> 135;
            case I2F_DIV1 -> 136;
            case I2F_MUL -> 137;
            case I2F_MAD0 -> 138;
            case I2F_MAD1 -> 139;
            case DIV_F2I -> 140;
            case F2I_MAXI -> 141;
            case F2I_SELECT1 -> 142;
            case F2I_ADDI -> 143;
            case FMOD_ADD -> 144;
            case BIT_AND_I2F -> 145;
            case BIT_OR_MULI -> 146;
            case MAX_F2I -> 147;
            case SELECT_MUL -> 148;
            case SELECT_ADD -> 149;
            case BIT_RSHIFT_BIT_AND -> 150;
            case BIT_LSHIFT_BIT_OR -> 151;
            case NEG_CMPLT -> 152;
            default -> -1;
        };
    }
}
