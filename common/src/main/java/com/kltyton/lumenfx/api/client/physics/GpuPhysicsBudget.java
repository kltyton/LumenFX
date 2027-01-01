package com.kltyton.lumenfx.api.client.physics;

import com.kltyton.lumenfx.effect.GpuPhysics.Solver;
import java.util.EnumMap;
import java.util.Map;
import java.util.Objects;

/**
 * Client-wide admission limits for native JSON physics. Hosts publish immutable settings.
 * Each submission list uses a stable snapshot. Other engines and non-physics emitters are unaffected.
 * Raising capacity reserves no GPU memory until content requests it.
 */
public final class GpuPhysicsBudget {
    public enum Quality { OFF, LOW, MEDIUM, HIGH, ULTRA, CUSTOM }

    public static final int MAX_WINDOWS = 64;
    public static final int MAX_SLOTS = 262144;
    public static final GpuPhysicsBudget OFF = preset(Quality.OFF, 0, 0, 0);
    public static final GpuPhysicsBudget LOW = preset(Quality.LOW, 8192, 4, 64);
    public static final GpuPhysicsBudget MEDIUM = preset(Quality.MEDIUM, 32768, 8, 256);
    public static final GpuPhysicsBudget HIGH = preset(Quality.HIGH, 65536, 16, 1024);
    public static final GpuPhysicsBudget ULTRA = preset(Quality.ULTRA, MAX_SLOTS, MAX_WINDOWS, 1024);

    private static volatile GpuPhysicsBudget current = HIGH;
    private final Quality quality;
    private final int slots, windows, routes;
    private final Map<Solver, Integer> overrides;
    private final int[] bySolver = new int[Solver.values().length];
    private final boolean adaptive;

    private GpuPhysicsBudget(Quality quality, int slots, int windows, int routes,
                             Map<Solver, Integer> overrides, boolean adaptive) {
        if (slots < 0 || slots > MAX_SLOTS || windows < 0 || windows > MAX_WINDOWS || routes < 0 || routes > 1024)
            throw new IllegalArgumentException("Invalid physics slot, world window or event route budget");
        var limits = new EnumMap<Solver, Integer>(Solver.class);
        overrides.forEach((solver, limit) -> {
            if (limit < 0 || limit > slots) throw new IllegalArgumentException("Invalid limit for " + solver);
            limits.put(solver, limit);
        });
        this.quality = quality;
        this.slots = slots;
        this.windows = windows;
        this.routes = routes;
        this.overrides = Map.copyOf(limits);
        for (Solver solver : Solver.values()) bySolver[solver.ordinal()] = limits.getOrDefault(solver, slots);
        this.adaptive = adaptive;
    }

    private static GpuPhysicsBudget preset(Quality quality, int slots, int windows, int routes) {
        return new GpuPhysicsBudget(quality, slots, windows, routes, Map.of(), false);
    }

    /** A zero solver override explicitly disables that solver. Limits apply across emitters. */
    public static GpuPhysicsBudget custom(int slots, int windows, int routes, Map<Solver, Integer> limits) {
        return new GpuPhysicsBudget(Quality.CUSTOM, slots, windows, routes, limits, false);
    }

    /** Damp new particle bursts under sustained pressure. Existing particles and lattice topology stay intact. */
    public GpuPhysicsBudget adaptive(boolean enabled) {
        return adaptive == enabled ? this : new GpuPhysicsBudget(quality, slots, windows, routes, overrides, enabled);
    }

    public static void configure(GpuPhysicsBudget settings) { current = Objects.requireNonNull(settings); }
    public static GpuPhysicsBudget current() { return current; }
    public Quality quality() { return quality; }
    public boolean adaptive() { return adaptive; }
    public int slots() { return slots; }
    public int slots(Solver solver) { return bySolver[solver.ordinal()]; }
    public int windows() { return windows; }
    public int routes() { return routes; }
}
