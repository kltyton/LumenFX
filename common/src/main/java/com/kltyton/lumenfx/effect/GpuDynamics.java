package com.kltyton.lumenfx.effect;

import java.util.List;
import org.jspecify.annotations.Nullable;
import net.minecraft.world.phys.Vec3;

/** Opt-in extensions. Groups are instance-local unless a host explicitly shares a ParticleDomain. */
public record GpuDynamics(int interactionGroup, int inletPhase, float tearRatio, List<Phase> phases,
                          float ambientTemperature, float heatExchange, float vorticity,
                          List<Light> lights, int shadowSteps, float history, float edgeSensitivity,
                          int scatterSteps, int surfaceSteps, int openFaces, int scatterOrders, boolean orientGrid,
                          @Nullable Vapor vapor, boolean clothSurface, boolean externalFeed) {
    /** Cool a cell below this temperature, leaving at least reserve units of gas. */
    public record Condensation(int phase, float below, float reserve) {
        public Condensation {
            bounded("condense.phase", phase, 0, 15);
            bounded("condense.below", below, 0, 800);
            bounded("condense.reserve", reserve, 0, Math.nextDown(4f));
        }
    }

    /** Convert parcels of the selected phase into density and heat in a sibling gas grid. */
    public record Vapor(String target, int phase, float density, @Nullable Condensation condense) {
        /** One work-list counter per return route, indexed by the gas grid. */
        public static final int MAX_RETURNS = 4;

        public Vapor(String target, int phase, float density) {
            this(target, phase, density, null);
        }

        public Vapor {
            if (target == null || target.isBlank()) throw new IllegalArgumentException("Missing vapor target");
            bounded("vapor.phase", phase, 0, 15);
            bounded("vapor.density", density, .001, 4);
        }
    }

    public GpuDynamics(int interactionGroup, int inletPhase, float tearRatio, List<Phase> phases,
                       float ambientTemperature, float heatExchange, float vorticity,
                       List<Light> lights, int shadowSteps, float history, float edgeSensitivity,
                       int scatterSteps, int surfaceSteps) {
        this(interactionGroup, inletPhase, tearRatio, phases, ambientTemperature, heatExchange, vorticity,
                lights, shadowSteps, history, edgeSensitivity, scatterSteps, surfaceSteps, 0, 1, false, null, false, false);
    }

    public GpuDynamics withGrid(int faces, int orders, boolean oriented) {
        return new GpuDynamics(interactionGroup, inletPhase, tearRatio, phases, ambientTemperature, heatExchange,
                vorticity, lights, shadowSteps, history, edgeSensitivity, scatterSteps, surfaceSteps, faces, orders, oriented, vapor, clothSurface, externalFeed);
    }

    public GpuDynamics withVapor(@Nullable Vapor value) {
        return new GpuDynamics(interactionGroup, inletPhase, tearRatio, phases, ambientTemperature, heatExchange,
                vorticity, lights, shadowSteps, history, edgeSensitivity, scatterSteps, surfaceSteps,
                openFaces, scatterOrders, orientGrid, value, clothSurface, externalFeed);
    }

    public GpuDynamics withSurfaceAndFeed(boolean surface, boolean external) {
        return new GpuDynamics(interactionGroup, inletPhase, tearRatio, phases, ambientTemperature, heatExchange,
                vorticity, lights, shadowSteps, history, edgeSensitivity, scatterSteps, surfaceSteps,
                openFaces, scatterOrders, orientGrid, vapor, surface, external);
    }

    public GpuDynamics(int interactionGroup, int inletPhase, float tearRatio, List<Phase> phases,
                       float ambientTemperature, float heatExchange, float vorticity,
                       List<Light> lights, int shadowSteps, float history, float edgeSensitivity, int scatterSteps) {
        this(interactionGroup, inletPhase, tearRatio, phases, ambientTemperature, heatExchange, vorticity,
                lights, shadowSteps, history, edgeSensitivity, scatterSteps, 0);
    }

    public GpuDynamics(int interactionGroup, int inletPhase, float tearRatio, List<Phase> phases,
                       float ambientTemperature, float heatExchange, float vorticity,
                       List<Light> lights, int shadowSteps, float history, float edgeSensitivity) {
        this(interactionGroup, inletPhase, tearRatio, phases, ambientTemperature, heatExchange, vorticity,
                lights, shadowSteps, history, edgeSensitivity, 0);
    }

    public static final GpuDynamics DEFAULT = new GpuDynamics(0, -1, 0, List.of(), 20, 0, 0, List.of(), 5, 0, 0);

    /** Temperature in degrees Celsius. -1 disables a transition. Latent heat is per unit mass. */
    public record Phase(float fraction, float density, float viscosity, float tension, float temperature,
                        float conductivity, float heatCapacity, float heatAbove, int heatTo,
                        float coolBelow, int coolTo, float latentHeat, Vec3 tint) {
        public Phase {
            bounded("fraction", fraction, 0, 1);
            bounded("density", density, .1f, 10);
            bounded("viscosity", viscosity, 0, 100);
            bounded("tension", tension, 0, 200);
            bounded("temperature", temperature, -273, 10000);
            bounded("conductivity", conductivity, 0, 100);
            bounded("heat_capacity", heatCapacity, .1f, 100);
            bounded("heat_above", heatAbove, -273, 10000);
            bounded("cool_below", coolBelow, -273, 10000);
            bounded("latent_heat", latentHeat, 0, 10000);
            if (heatTo >= 0 && coolTo >= 0 && coolBelow >= heatAbove)
                throw new IllegalArgumentException("overlapping phase thresholds");
            vector("tint", tint, 0, 1);
        }
    }

    /** Origin relative to the emitter in blocks, or direction toward a distant light for radius zero. */
    public record Light(Vec3 position, float radius, Vec3 color, float intensity) {
        public Light {
            vector("position", position, -4096, 4096);
            bounded("radius", radius, 0, 4096);
            if (radius == 0 && position.lengthSqr() < 1e-10) throw new IllegalArgumentException("zero light direction");
            vector("color", color, 0, 1);
            bounded("intensity", intensity, 0, 64);
        }
    }

    public GpuDynamics {
        phases = List.copyOf(phases);
        lights = List.copyOf(lights);
        bounded("interaction_group", interactionGroup, 0, 65535);
        if (tearRatio != 0) bounded("tear_ratio", tearRatio, 1.01f, 100);
        bounded("ambient_temperature", ambientTemperature, -273, 10000);
        bounded("heat_exchange", heatExchange, 0, 100);
        bounded("vorticity", vorticity, 0, 100);
        bounded("shadow_steps", shadowSteps, 0, 32);
        bounded("scatter_steps", scatterSteps, 0, 8);
        bounded("surface_steps", surfaceSteps, 0, 32);
        bounded("open_faces", openFaces, 0, 63);
        bounded("scatter_orders", scatterOrders, 1, 4);
        if (scatterOrders > 1 && scatterSteps == 0)
            throw new IllegalArgumentException("scatter_orders needs scatter_steps");
        bounded("history", history, 0, .98f);
        bounded("edge_sensitivity", edgeSensitivity, 0, 128);
        if (vapor != null && vapor.phase() >= phases.size())
            throw new IllegalArgumentException("vapor requires a defined liquid phase");
        if (vapor != null && vapor.condense() != null) {
            var cooling = vapor.condense();
            if (cooling.phase() >= phases.size() || cooling.phase() == vapor.phase())
                throw new IllegalArgumentException("condense requires a distinct defined return phase");
            var liquid = phases.get(cooling.phase());
            if (liquid.heatTo() == vapor.phase() && cooling.below() >= liquid.heatAbove())
                throw new IllegalArgumentException("condensation must be colder than vaporization");
            float minimum = Float.POSITIVE_INFINITY;
            for (int k = 0; k < phases.size(); k++) {
                var inlet = phases.get(k);
                if (inletPhase == k || (inletPhase < 0 && inlet.fraction() > 0))
                    minimum = Math.min(minimum, inlet.density());
            }
            if (Math.rint(minimum * vapor.density() * 65536f) > (4f - cooling.reserve()) * 65536f)
                throw new IllegalArgumentException("no inlet parcel fits above the gas reserve");
        }
        if (phases.size() > 16 || lights.size() > 4) throw new IllegalArgumentException("maximum 16 phases or 4 lights");
        if (inletPhase < -1 || inletPhase >= phases.size()) throw new IllegalArgumentException("invalid inlet_phase");
        double sum = 0;
        for (int i = 0; i < phases.size(); i++) {
            var p = phases.get(i);
            sum += p.fraction();
            if (p.heatTo() < -1 || p.heatTo() >= phases.size() || p.heatTo() == i
                    || p.coolTo() < -1 || p.coolTo() >= phases.size() || p.coolTo() == i)
                throw new IllegalArgumentException("invalid phase target at index " + i);
        }
        if (!phases.isEmpty() && Math.abs(sum - 1) > .00001)
            throw new IllegalArgumentException("phase fractions must sum to one");
        if (phases.isEmpty() && (heatExchange != 0 || ambientTemperature != 20))
            throw new IllegalArgumentException("thermal settings require phases");
    }

    /** A converted parcel retains its mass, but may occupy up to 100 times its original volume. */
    public boolean changesPhase() {
        for (int i = 0; i < phases.size(); i++) {
            Phase phase = phases.get(i);
            if (phase.heatTo() >= 0 || phase.coolTo() >= 0) return true;
        }
        return false;
    }

    public boolean advancedVolume() {
        return orientGrid || !lights.isEmpty() || shadowSteps != 5 || scatterSteps != 0 || history > 0 || edgeSensitivity > 0;
    }

    void validate(GpuPhysics.Solver solver, GpuPhysics.Medium m) {
        if (interactionGroup != 0 && !(solver.code >= 1 && solver.code <= 4 || solver.code >= 9 && m.resolution() > 0))
            throw new IllegalArgumentException("interaction_group needs a neighbour or reconstructed gas solver");
        if ((!phases.isEmpty() || vorticity != 0) && solver != GpuPhysics.Solver.LIQUID)
            throw new IllegalArgumentException("phases and vorticity require liquid");
        if (!phases.isEmpty() && (m.fraction() != 0 || m.densityRatio() != 1 || m.tension() != 0))
            throw new IllegalArgumentException("phases replaces phase_fraction, density_ratio and tension");
        if (tearRatio != 0 && solver != GpuPhysics.Solver.ROPE && solver != GpuPhysics.Solver.CLOTH)
            throw new IllegalArgumentException("tear_ratio needs rope or cloth");
        if (surfaceSteps > 0 && (solver != GpuPhysics.Solver.LIQUID || m.resolution() == 0))
            throw new IllegalArgumentException("surface_steps requires reconstructed liquid");
        if (clothSurface && solver != GpuPhysics.Solver.CLOTH)
            throw new IllegalArgumentException("cloth_surface requires cloth");
        if (externalFeed && solver.code < 9)
            throw new IllegalArgumentException("external_feed requires smoke or fire");
        if (openFaces != 0 && (solver.code < 8 || solver.code == 8 && (openFaces & 12) != 0))
            throw new IllegalArgumentException("open_faces requires a grid face (no Y faces on shallow water)");
        if (advancedVolume() && (solver.code < 9 || m.resolution() == 0))
            throw new IllegalArgumentException("volume optics require smoke/fire with resolution");
    }

    private static void vector(String field, Vec3 v, float low, float high) {
        bounded(field, v.x, low, high);
        bounded(field, v.y, low, high);
        bounded(field, v.z, low, high);
    }

    private static void bounded(String field, double value, double low, double high) {
        if (!(value >= low && value <= high)) throw new IllegalArgumentException("invalid gpu_physics." + field);
    }
}
