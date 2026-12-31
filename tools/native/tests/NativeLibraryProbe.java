package com.kltyton.lumenfx.client.simulation.niagara;

import com.kltyton.lumenfx.client.audio.NativeAudio;
import com.kltyton.lumenfx.client.audio.wave.NativeWaveProbe;
import com.kltyton.lumenfx.client.render.math.NativeSceneMath;

/** Run with the unmodified LWJGL loader and the candidate native resources on the class path. */
public final class NativeLibraryProbe {
    public static void main(String[] args) {
        if (NativeVectorMath.initialize() == 0 || NativeAudio.initialize() == 0)
            throw new AssertionError("Native library did not load");
        if (NativeSceneMath.power(2, 5) != 32f) throw new AssertionError("power");
        double[] identity = new double[4];
        NativeSceneMath.rotatorQuaternion(0, 0, 0, identity);
        if (identity[0] != 0 || identity[1] != 0 || identity[2] != 0 || identity[3] != 1)
            throw new AssertionError("rotation");
        // OP_ADD. Check a full SIMD group, a tiled group and the four-lane tail.
        int n = 132;
        int[] slab = new int[3 * n];
        for (int i = 0; i < n; i++) {
            slab[i] = Float.floatToRawIntBits(i);
            slab[n + i] = Float.floatToRawIntBits(0.5f);
        }
        NativeVectorMath.executeBlock(slab, new int[]{0, n, 2 * n}, new int[]{1, 1, 1},
                new int[]{0, 2, 0, 0, 1, 0, 0, 0}, 1, n, 0, false, null);
        for (int i = 0; i < n; i++) {
            if (Float.intBitsToFloat(slab[2 * n + i]) != i + 0.5f) throw new AssertionError("SIMD lane " + i);
        }
        NativeWaveProbe.check();
        System.out.printf("Loaded math and audio on %s %s, AVX2=%s, %d lanes and PCM verified%n",
                System.getProperty("os.name"), System.getProperty("os.arch"), NativeVectorMath.supportsAvx2(), n);
    }
}
