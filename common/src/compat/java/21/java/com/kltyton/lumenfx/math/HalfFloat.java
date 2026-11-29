package com.kltyton.lumenfx.math;

/** Java 21+ IEEE-754 binary16 conversion delegating directly to HotSpot F16C/AVX-512 intrinsics. */
public final class HalfFloat {
    private HalfFloat() { }

    public static float toFloat(short half) {
        return Float.float16ToFloat(half);
    }

    public static short fromFloat(float value) {
        return Float.floatToFloat16(value);
    }
}
