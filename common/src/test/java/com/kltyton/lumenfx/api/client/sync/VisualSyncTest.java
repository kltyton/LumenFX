package com.kltyton.lumenfx.api.client.sync;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import com.kltyton.lumenfx.api.sync.VisualSync;
import com.kltyton.lumenfx.api.sync.VisualSync.Anchor;
import com.kltyton.lumenfx.api.sync.VisualSync.Start;
import com.kltyton.lumenfx.api.sync.VisualSync.Stop;
import com.kltyton.lumenfx.api.sync.VisualSync.Update;
import com.kltyton.lumenfx.api.sync.VisualTracker;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class VisualSyncTest {
    static Start event(long id, boolean persistent) {
        return new Start(id, "demo:fx", "demo:world", new Anchor(0, 0, 0, 7, "手"),
                100, 100, 42, persistent, Map.of("User.Gain", .5f));
    }

    @Test void codecRejectsBrokenFrames() {
        for (var msg : List.<VisualSync.Message>of(event(1, true), new Stop(5), new Update(1, Map.of("k", 1f)))) {
            var bytes = VisualSync.encode(msg);
            assertEquals(msg, VisualSync.decode(bytes));
            for (int i = 0; i < bytes.length; i++) {
                byte[] cut = Arrays.copyOf(bytes, i);
                assertThrows(IllegalArgumentException.class, () -> VisualSync.decode(cut));
            }
            assertThrows(IllegalArgumentException.class, () -> VisualSync.decode(Arrays.copyOf(bytes, bytes.length + 1)));
            bytes[0]++;
            assertThrows(IllegalArgumentException.class, () -> VisualSync.decode(bytes));
        }
        assertThrows(IllegalArgumentException.class, () -> new Update(1, Map.of("x", Float.NaN)));
        assertThrows(IllegalArgumentException.class, () -> new Update(1, Map.of("手".repeat(22), 1f)));
        assertThrows(IllegalArgumentException.class, () -> VisualSync.decode(new byte[2049]));
    }

    @Test void lateJoinAndEntityRemoval() {
        var sent = new ArrayList<VisualSync.Message>();
        var tracker = new VisualTracker<String>((player, bytes) -> sent.add(VisualSync.decode(bytes)));
        tracker.tick(100);
        tracker.play(event(1, true), 16);
        tracker.play(event(2, false), 16);
        var latest = Map.of("User.Gain", .75f);
        tracker.update(new Update(1, latest));
        tracker.tick(110);
        tracker.track("a", "demo:other", 0, 0, 0);
        assertTrue(sent.isEmpty());
        tracker.track("a", "demo:world", 16, 0, 0);
        assertEquals(1, sent.size());
        Start recovered = (Start) sent.get(0);
        assertEquals(latest, recovered.parameters());
        assertEquals(100, recovered.startTick());
        assertEquals(42, recovered.seed());
        tracker.move(1, 100, 0, 0);
        assertEquals(new Stop(1), sent.get(1));
        tracker.track("a", "demo:world", 100, 0, 0);
        assertEquals(100, ((Start) sent.get(2)).anchor().x());
        tracker.unload("demo:world", 7);
        assertEquals(new Stop(1), sent.get(3));
        assertEquals(0, tracker.size());
        tracker.close();
        assertThrows(IllegalStateException.class, () -> tracker.tick(111));
    }

    @Test void oneShotDisconnectAndShutdown() {
        var sent = new ArrayList<VisualSync.Message>();
        var tracker = new VisualTracker<String>((player, bytes) -> sent.add(VisualSync.decode(bytes)));
        tracker.tick(100);
        tracker.track("a", "demo:world", 0, 0, 0);
        tracker.play(event(1, false), 16);
        tracker.disconnect("a");
        tracker.track("a", "demo:world", 0, 0, 0);
        tracker.play(event(2, true), 16);
        tracker.close();
        assertEquals(List.of(event(1, false), event(2, true), new Stop(2)), sent);
    }

    @Test void handlePolicyAndDraining() {
        var created = new ArrayList<EffectHandle>();
        var pose = new Pose[]{Pose.at(Vec3.ZERO)};
        var rule = new VisualReceiver.Rule(4, 100, Map.of("User.Gain", new VisualReceiver.Range(0, 1)),
                Set.of("手"), true);
        var receiver = new VisualReceiver("demo:world", 110, Map.of("demo:fx", rule), 4,
                (s, p, age) -> {
                    assertTrue(age >= 10);
                    var handle = new EffectHandle(p.position());
                    created.add(handle);
                    return handle;
                }, (id, bone) -> pose[0]);
        assertTrue(receiver.accept(VisualSync.encode(event(1, true))));
        assertFalse(receiver.accept(VisualSync.encode(event(2, true))));
        var handle = created.get(0);
        assertEquals(.5f, handle.niagaraAgeUpdate().desiredAge());
        assertFalse(receiver.accept(VisualSync.encode(new Update(1, Map.of("User.Gain", 2f)))));
        assertEquals(1, handle.input().parameters().size());
        assertTrue(receiver.accept(VisualSync.encode(new Update(1, Map.of()))));
        assertTrue(handle.input().parameters().isEmpty());
        pose[0] = Pose.at(new Vec3(1, 2, 3));
        receiver.tick(111);
        assertEquals(pose[0].position(), handle.input().pose().position());
        for (int i = 0; i < 64; i++) assertTrue(receiver.accept(VisualSync.encode(new Update(1, Map.of()))));
        assertFalse(receiver.accept(VisualSync.encode(new Update(1, Map.of()))));
        assertTrue(receiver.accept(VisualSync.encode(new Stop(1))));
        assertTrue(handle.stopping());
        assertEquals(4, receiver.usedCost());
        handle.invalidate();
        receiver.tick(112);
        assertEquals(0, receiver.usedCost());
        assertTrue(receiver.accept(VisualSync.encode(event(2, true))));
        pose[0] = null;
        receiver.tick(113);
        assertTrue(created.get(1).stopping());
        assertEquals(0, receiver.size());
        receiver.close();
        assertFalse(receiver.accept(VisualSync.encode(event(3, false))));
    }
}
