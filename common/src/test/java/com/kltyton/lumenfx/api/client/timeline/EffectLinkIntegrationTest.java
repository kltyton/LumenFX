package com.kltyton.lumenfx.api.client.timeline;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.UnityParticleCollisionEvent;
import java.util.List;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class EffectLinkIntegrationTest {
    @Test void collisionSpawnsAtHitAndTimerUsesAttachedPose() {
        var root = new EffectHandle(new Vec3(2, 3, 4));
        var hit = new UnityParticleCollisionEvent.Hit(1, new Vec3(1, 2, 3), new Vec3(0, 1, 0), new Vec3(3, 0, 4));
        var collider = new UnityParticleCollisionEvent.Collider(UnityParticleCollisionEvent.Kind.BLOCK, 1);
        try (var links = new EffectLinks((id, pos, seed) -> {
            assertEquals(hit.intersection(), pos);
            assertEquals(42, seed);
            return new EffectHandle(pos);
        }, EffectLinks.Limits.DEFAULT)) {
            root.setUnityCollisionListener(event -> links.collisions(root, event, 42));
            links.on(EffectLinks.Kind.COLLISION, 1, event -> event.value() == 5,
                    event -> links.spawn(Identifier.parse("lfx_lab:sparks")));
            links.on(EffectLinks.Kind.TIMER, 1, event -> true,
                    event -> assertEquals(root.input().pose().position(), event.position()));
            root.publishUnityCollisionEvents(List.of(new UnityParticleCollisionEvent("rain", collider, List.of(hit))));
            var clock = new EffectTimeline(new EffectTimeline.Clip(20, 0, 10, 1, 1, 0),
                    List.of(new EffectTimeline.Cue(0, "play")));
            clock.step(frame -> assertEquals(1, frame.publish(links, root, 0)));
            assertEquals(3, links.drain());
        }
    }
}
