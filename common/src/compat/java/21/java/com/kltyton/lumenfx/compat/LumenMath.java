package com.kltyton.lumenfx.compat;

/** Java 21+ clamp helpers delegating directly to JDK Math.clamp. */
public final class LumenMath {
    private LumenMath() { }

    public static int clamp(long value, int min, int max) {
        return Math.clamp(value, min, max);
    }

    public static int clamp(int value, int min, int max) {
        return Math.clamp(value, min, max);
    }

    public static long clamp(long value, long min, long max) {
        return Math.clamp(value, min, max);
    }

    public static float clamp(float value, float min, float max) {
        return Math.clamp(value, min, max);
    }

    public static double clamp(double value, double min, double max) {
        return Math.clamp(value, min, max);
    }

    public static int ceilDiv(int x, int y) {
        return Math.ceilDiv(x, y);
    }

    public static long ceilDiv(long x, long y) {
        return Math.ceilDiv(x, y);
    }

    public static long ceilDiv(long x, int y) {
        return Math.ceilDiv(x, y);
    }
}
