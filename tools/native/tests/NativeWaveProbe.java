package com.kltyton.lumenfx.client.audio.wave;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/** Drives the actual direct-buffer callback without opening an audio device. */
public final class NativeWaveProbe {
    public static void check() {
        var pcm = ByteBuffer.allocateDirect(8).order(ByteOrder.nativeOrder());
        pcm.putShort((short) 32767).putShort((short) 0).putShort((short) -32767).putShort((short) 0);
        var out = ByteBuffer.allocateDirect(16).order(ByteOrder.nativeOrder());
        long voice = NativeWavePlayback.create(pcm, 48000, 48000, 1, 0, false, 1, 20000);
        if (voice == 0) throw new AssertionError("create");
        try {
            if (NativeWavePlayback.callback() == 0) throw new AssertionError("callback");
            NativeWavePlayback.parameters(voice, 1, 20000);
            if (NativeWavePlayback.render(voice, out, 17) != 0) throw new AssertionError("buffer overrun");
            if (NativeWavePlayback.render(voice, out, 16) != 16 || out.getFloat(0) != 1f ||
                    out.getFloat(4) != 0 || out.getFloat(8) != -1f || out.getFloat(12) != 0)
                throw new AssertionError("PCM");
            if (NativeWavePlayback.render(voice, out, 16) != 0) throw new AssertionError("end of stream");
        } finally {
            NativeWavePlayback.destroy(voice);
        }
    }
}
