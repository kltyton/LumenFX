package com.kltyton.lumenfx.client.compat.interop;

import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.field;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.method;
import static com.kltyton.lumenfx.client.compat.interop.OptionalBinding.type;

import com.kltyton.lumenfx.api.client.playback.VfxReplay;
import com.kltyton.lumenfx.api.client.playback.VfxReplay.Sample;
import com.kltyton.lumenfx.client.compat.interop.OptionalBinding.Access;
import org.jspecify.annotations.Nullable;

/** Reads playback position, never renderer frame number, wall time or a second application of replay speed. */
public final class ReplaySources {
    private record Flash(Access server, Access tick, Access paused) {}
    private record Replay(Access instance, Access handler, Access sender, Access timestamp, Access paused) {}

    private static final OptionalBinding<Flash> FLASH = new OptionalBinding<>("flashback", () -> {
        Class<?> main = type("com.moulberry.flashback.Flashback");
        Class<?> server = type("com.moulberry.flashback.playback.ReplayServer");
        return new Flash(method(main, "getReplayServer"), method(server, "getPartialReplayTick"),
                field(server, "replayPaused"));
    });
    private static final OptionalBinding<Replay> REPLAY = new OptionalBinding<>("replaymod", () -> {
        Class<?> main = type("com.replaymod.replay.ReplayModReplay");
        Class<?> handler = type("com.replaymod.replay.ReplayHandler");
        Class<?> sender = type("com.replaymod.replay.ReplaySender");
        return new Replay(field(main, "instance"), method(main, "getReplayHandler"),
                method(handler, "getReplaySender"), method(sender, "currentTimeStamp"), method(sender, "paused"));
    });

    private ReplaySources() {}

    public static @Nullable Sample current() {
        Sample manual = VfxReplay.current();
        if (manual != null) return manual;
        Flash flash = FLASH.get();
        if (flash != null) {
            try {
                Object server = flash.server.read();
                if (server != null) return new Sample(server, (double) flash.tick.read(server) / 20.0,
                        (boolean) flash.paused.read(server), VfxReplay.automaticEpoch());
            } catch (RuntimeException | LinkageError failure) {
                FLASH.failed(failure);
            }
        }
        Replay replay = REPLAY.get();
        if (replay != null) {
            try {
                Object instance = replay.instance.read();
                Object handler = instance == null ? null : replay.handler.read(instance);
                Object sender = handler == null ? null : replay.sender.read(handler);
                if (sender != null) return new Sample(handler, (int) replay.timestamp.read(sender) / 1000.0,
                        (boolean) replay.paused.read(sender), VfxReplay.automaticEpoch());
            } catch (RuntimeException | LinkageError failure) {
                REPLAY.failed(failure);
            }
        }
        return null;
    }
}
