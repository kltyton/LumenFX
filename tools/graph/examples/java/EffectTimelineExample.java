package examples;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.api.client.VfxEffects;
import com.kltyton.lumenfx.api.client.timeline.EffectLinks;
import com.kltyton.lumenfx.api.client.timeline.EffectTimeline;
import java.util.List;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.resources.Identifier;
import net.minecraft.world.phys.Vec3;

/** Enable examples/gpu-physics-pack first. Create on the client thread, close on level unload. */
public final class EffectTimelineExample implements AutoCloseable {
    private final EffectHandle fire;
    private final EffectLinks links;
    private final EffectTimeline clock = new EffectTimeline(new EffectTimeline.Clip(20, 0, 20, 3, 4, 123),
            List.of(new EffectTimeline.Cue(5, "burst")));

    public EffectTimelineExample(ClientLevel level, Vec3 position) {
        fire = VfxEffects.spawn(level, Identifier.parse("lfx_lab:campfire"), position, 123L);
        links = new EffectLinks(level, EffectLinks.Limits.DEFAULT);
        links.on(EffectLinks.Kind.TIMER, 0, e -> e.source() == fire && e.key().equals("burst"),
                e -> links.spawn(Identifier.parse("lfx_lab:sparks")));
    }

    /** The clock controls cue emission. Particle simulation continues under its own host clock. */
    public void clientTick(double globalScale) {
        clock.advance(0.05, globalScale, frame -> frame.publish(links, fire, 0));
        links.drain();
    }

    @Override public void close() {
        links.close();
        fire.close();
    }
}
