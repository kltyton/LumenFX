package com.kltyton.lumenfx.api.client.physics;

import java.util.Map;

/**
 * Host-owned wiring for optional inter-instance GPU events. Keys in outputs are
 * emitter names. Keys in inputs are external source aliases declared by on_event.
 * Tokens have identity semantics and retain neither the effect nor the world.
 * Bind one publisher and any number of subscribers in the same submission.
 */
public record ParticleEventPorts(Map<String, Port> outputs, Map<String, Port> inputs) {
    public static final class Port {}
    public static final ParticleEventPorts NONE = new ParticleEventPorts(Map.of(), Map.of());

    public ParticleEventPorts {
        outputs = Map.copyOf(outputs);
        inputs = Map.copyOf(inputs);
        if (outputs.size() > 256 || inputs.size() > 256
                || outputs.keySet().stream().anyMatch(String::isBlank)
                || inputs.keySet().stream().anyMatch(String::isBlank))
            throw new IllegalArgumentException("Expected at most 256 named event ports in each direction");
    }

    public static ParticleEventPorts publish(String emitter, Port port) {
        return new ParticleEventPorts(Map.of(emitter, port), Map.of());
    }

    public static ParticleEventPorts subscribe(String alias, Port port) {
        return new ParticleEventPorts(Map.of(), Map.of(alias, port));
    }
}
