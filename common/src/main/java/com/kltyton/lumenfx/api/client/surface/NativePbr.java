package com.kltyton.lumenfx.api.client.surface;

import com.kltyton.lumenfx.client.surface.nativepbr.NativePbrRuntime;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.resources.Identifier;

/** Optional vanilla material evaluation. Each library consumer owns only its own request. */
public final class NativePbr {
    public enum Mode { AUTO, ON, OFF }

    public record Options(Mode mode, boolean entities, boolean blocks, boolean items) {
        public static final Options DEFAULT = new Options(Mode.AUTO, true, true, true);

        public Options {
            Objects.requireNonNull(mode);
        }

        public boolean enabled(boolean requested) {
            return mode == Mode.ON || (mode == Mode.AUTO && requested);
        }
    }

    private static final Set<Identifier> REQUESTS = ConcurrentHashMap.newKeySet();

    private NativePbr() {}

    /** Thread safe. Never writes the player's file. AUTO with no requests is off. */
    public static void request(Identifier owner, boolean enable) {
        if (enable) REQUESTS.add(owner);
        else REQUESTS.remove(owner);
    }

    public static boolean requested() { return !REQUESTS.isEmpty(); }

    public static Options options() { return NativePbrRuntime.options(); }

    /** Effective state of the last render frame, including shader pack arbitration. */
    public static boolean active() { return NativePbrRuntime.active(); }
}
