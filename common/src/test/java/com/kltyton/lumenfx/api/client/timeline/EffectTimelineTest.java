package com.kltyton.lumenfx.api.client.timeline;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.EffectHandle.Pose;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class EffectTimelineTest {
    private final EffectHandle root = new EffectHandle(Vec3.ZERO);

    private EffectLinks.Event event(String key) {
        return new EffectLinks.Event(root, EffectLinks.Kind.USER, key, Vec3.ZERO, 0, 5);
    }

    @Test void priorityOverflowReentrancyAndWorkerDelivery() {
        var seen = new ArrayList<String>();
        try (var links = new EffectLinks((id, pos, seed) -> fail(), new EffectLinks.Limits(2, 1, 8, 1))) {
            links.on(EffectLinks.Kind.USER, 0, e -> true, e -> {
                seen.add(e.key());
                assertFalse(links.post(e, 1));
                assertThrows(IllegalStateException.class, links::drain);
            });
            var sub = links.on(EffectLinks.Kind.USER, 1, e -> true, e -> seen.add("priority"));
            assertTrue(CompletableFuture.supplyAsync(() -> links.post(event("a"), 0)).join());
            assertTrue(links.post(event("b"), 1));
            assertFalse(links.post(event("c"), 2));
            assertEquals(1, links.drain());
            sub.close();
            assertEquals(1, links.drain());
            assertEquals(List.of("priority", "b", "a"), seen);
            assertEquals(3, links.rejected());
        }
    }

    @Test void childLineageAndLifetimeBudget() {
        var spawned = new ArrayList<EffectHandle>();
        var id = Identifier.parse("lfx_lab:sparks");
        try (var links = new EffectLinks((key, pos, seed) -> {
            var handle = new EffectHandle(pos);
            spawned.add(handle);
            return handle;
        }, new EffectLinks.Limits(16, 16, 8, 2))) {
            links.on(EffectLinks.Kind.USER, 0, e -> true, e -> links.spawn(id));
            links.on(EffectLinks.Kind.SPAWN, 0, e -> true, e -> assertNull(links.spawn(id)));
            for (int i = 0; i < 3; i++) {
                assertTrue(links.post(event("go"), 0));
                links.drain();
            }
            assertEquals(2, spawned.size());
            assertEquals(3, links.rejected());
        }
        assertTrue(spawned.stream().allMatch(EffectHandle::stopping));
        assertFalse(root.stopping());
    }

    @Test void deterministicDelaySubstepsPauseScrubAndCues() {
        var clock = new EffectTimeline(new EffectTimeline.Clip(20, 1, 2, 2, 2, 40),
                List.of(new EffectTimeline.Cue(0, "spark")));
        var frames = new ArrayList<EffectTimeline.Frame>();
        clock.scale(0.5);
        assertEquals(2, clock.advance(0.25, 2, frames::add));
        assertEquals(1, frames.size());
        var saved = clock.snapshot();
        clock.pause(true);
        assertEquals(0, clock.advance(1, 1, frames::add));
        assertTrue(clock.step(frames::add));
        clock.restore(saved);
        assertEquals(2, clock.advance(0, 1, frames::add));
        assertEquals(frames.get(1), frames.get(2));
        assertEquals(40, frames.get(3).seed());
        assertEquals("spark", frames.get(3).cues().getFirst().key());
        assertEquals(1, clock.advance(0, 1, frames::add));
        assertTrue(clock.finished());
        clock.seek(0);
        assertTrue(clock.sample(0).isEmpty());
        assertThrows(IllegalArgumentException.class, () -> clock.scale(Double.NaN));
    }

    @Test void ringInterpolationBackwardSamplingAndDiscontinuities() {
        var poses = new PoseHistory(2, 4, 2);
        for (int i = 0; i <= 2; i++) poses.record("world", i, Pose.at(new Vec3(i, 0, 0)));
        poses.apply(root, 1.5);
        assertEquals(1.5, root.input().pose().position().x);
        assertEquals(1, poses.sample(0).orElseThrow().position().x);
        poses.record("world", 3, Pose.at(new Vec3(10, 0, 0)));
        assertEquals(1, poses.size());
        poses.record("nether", 4, Pose.at(new Vec3(11, 0, 0)));
        assertEquals(1, poses.size());
        poses.record("nether", 3, Pose.at(new Vec3(10, 0, 0)));
        assertEquals(1, poses.size());
    }
}
