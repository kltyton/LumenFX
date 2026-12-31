package com.kltyton.lumenfx.client.audio;

import com.kltyton.lumenfx.platform.LumenNativeLibrary;
import org.lwjgl.system.SharedLibrary;

/** Loads the platform audio operations shared by capture and source cue evaluation. */
public final class NativeAudio {
    private static final SharedLibrary LIBRARY = LumenNativeLibrary.load(NativeAudio.class, "lumenfx_audio");

    public static long initialize() { return LIBRARY.address(); }
}
