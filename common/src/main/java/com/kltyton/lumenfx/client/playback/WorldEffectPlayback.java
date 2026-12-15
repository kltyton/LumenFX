package com.kltyton.lumenfx.client.playback;

import com.kltyton.lumenfx.api.client.EffectHandle;
import com.kltyton.lumenfx.client.simulation.EffectInstance;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.Predicate;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;

/** Owns the world effect handles on the client thread. Each effect advances at its authored cadence. */
public final class WorldEffectPlayback {
    private static final AtomicInteger WORLD_RESET_EPOCH = new AtomicInteger(1);

    public static int worldResetEpoch() {
        return WORLD_RESET_EPOCH.get();
    }

    public static void markParticlesCleared() {
        WORLD_RESET_EPOCH.incrementAndGet();
    }

    public static void onParticleEngineTick() {
        // Reserved for client particle-engine tick synchronization.
    }

    public record Scope(ClientLevel level, long resourceGeneration, int particleGeneration) {
        public static Scope capture(ClientLevel level, long resourceGeneration) {
            return new Scope(level, resourceGeneration, worldResetEpoch());
        }

        public boolean current(@Nullable ClientLevel level, long resourceGeneration, int particleGeneration) {
            return this.level == level && this.resourceGeneration == resourceGeneration
                    && this.particleGeneration == particleGeneration;
        }
    }

    public sealed interface Active permits FrameEffect {
        EffectHandle handle();

        void discard();
    }

    public record FrameEffect(EffectInstance instance, long activation) implements Active {
        @Override
        public EffectHandle handle() {
            return instance.handle();
        }

        @Override
        public void discard() {
            instance.close();
        }
    }

    private final Map<EffectHandle, Active> active = new LinkedHashMap<>();
    private final Collection<Active> ordered = Collections.unmodifiableCollection(active.values());
    private int frameEffectCount;
    private long frameActivation;

    public long frameActivation() {
        return frameActivation;
    }

    public boolean hasFrameEffects() {
        return frameEffectCount != 0;
    }

    public boolean anyLiveFrameEffect(Predicate<FrameEffect> predicate) {
        if (!hasFrameEffects()) return false;
        for (var value : ordered) {
            if (value instanceof FrameEffect effect && effect.handle().isAlive() && predicate.test(effect)) return true;
        }
        return false;
    }

    public Collection<Active> activeEffects() {
        return ordered;
    }

    public void addFrameEffect(EffectInstance instance) {
        add(new FrameEffect(instance, ++frameActivation));
        frameEffectCount++;
    }

    private void add(Active effect) {
        if (active.putIfAbsent(effect.handle(), effect) != null) {
            throw new IllegalStateException("Effect handle is already playing");
        }
    }

    public void collectFrameEffects(List<EffectInstance> output, Consumer<EffectInstance> reclaim) {
        if (!hasFrameEffects()) return;
        EffectTeardown teardown = null;
        var iterator = active.values().iterator();
        while (iterator.hasNext()) {
            if (!(iterator.next() instanceof FrameEffect effect)) continue;
            if (effect.handle().isAlive()) {
                output.add(effect.instance());
            } else {
                iterator.remove();
                frameEffectCount--;
                if (teardown == null) teardown = new EffectTeardown();
                teardown.run(() -> reclaim.accept(effect.instance()));
            }
        }
        if (teardown != null) teardown.close();
    }

    public void afterParticleTick(ClientLevel level) {
        // Unified frame effects advance cleanly in VfxEngine; retained for lifecycle symmetry.
    }

    public void discardFrameEffects() {
        discardAll();
    }

    public void discardAll() {
        if (frameEffectCount == 0 && active.isEmpty()) return;
        try (var teardown = new EffectTeardown()) {
            var iterator = active.values().iterator();
            while (iterator.hasNext()) {
                var effect = iterator.next();
                iterator.remove();
                if (effect instanceof FrameEffect) frameEffectCount--;
                effect.handle().invalidate();
                teardown.run(effect::discard);
            }
        }
    }
}
