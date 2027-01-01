package com.kltyton.lumenfx.effect;

import net.minecraft.world.phys.Vec3;
import org.jspecify.annotations.Nullable;

/** World units are blocks and seconds. A null emitter field incurs no solver storage or dispatch. */
public record GpuPhysics(Solver solver, float radius, float range, float strength, float damping,
                         float cohesion, float alignment, float maxSpeed, float restitution,
                         float friction, int iterations, int neighbors, int columns, float compliance,
                         int worldRadius, float attraction, float vortex, Vec3 wind, float restDensity, boolean entityCollisions,
                         float environment, float waveDrive, @Nullable EventInput onEvent, Lattice lattice,
                         Medium medium, GpuDynamics dynamics) {
    /** Optional reconstruction and two-phase settings. Zero resolution preserves particle drawing. */
    public record Medium(int resolution, float spacing, float iso, float extinction, float anisotropy,
                         float fraction, float densityRatio, float tension, float buoyancy) {
        public static final Medium DEFAULT = new Medium(0, 0.1f, 0.35f, 3, 0.2f, 0, 1, 0, 0);
        public Medium {
            bounded("resolution", resolution, 0, 128);
            if (resolution > 0 && resolution < 8) throw new IllegalArgumentException("resolution must be zero or >=8");
            bounded("spacing", spacing, 0.005f, 8);
            bounded("iso", iso, 0.001, 64);
            bounded("extinction", extinction, 0.01f, 100);
            bounded("anisotropy", anisotropy, -0.9f, 0.9f);
            bounded("phase_fraction", fraction, 0, 1);
            bounded("density_ratio", densityRatio, 0.1f, 10);
            bounded("tension", tension, 0, 200);
            bounded("buoyancy", buoyancy, -100, 100);
        }

        /** Full traversal domain, independent of how many crossings can be emitted. */
        public int quads(Solver solver) {
            if (resolution == 0) return 0;
            if (solver == Solver.LIQUID) return 3 * resolution * resolution * resolution;
            return resolution * resolution;
        }

        /**
         * Each sign-changing edge touches exactly one positive sample and each sample
         * has at most six neighbours. JsonMediumShader.splat deposits less than eight
         * Q12 units of total mass per particle (see the interval bound in the tests).
         * The second layer only selects colour and does not add crossings.
         */
        public int maxOutputQuads(Solver solver, int particles) {
            if (particles < 0) throw new IllegalArgumentException("negative particle capacity");
            int domain = quads(solver);
            if (resolution == 0 || solver != Solver.LIQUID) return domain;
            int threshold = (int) (iso * 4096);
            long positive = 8L * 4096 * particles / threshold;
            return (int) Math.min(domain, 6 * positive);
        }
    }

    /** A phase transition changes the splat weight, invalidating the fixed-mass sparsity bound. */
    public int maxOutputQuads(int particles) {
        if (particles < 0) throw new IllegalArgumentException("negative particle capacity");
        if (dynamics.clothSurface()) return Math.multiplyExact(2 * (columns - 1), Math.max(0, particles / columns - 1));
        return dynamics.changesPhase() && particles > 0 ? medium.quads(solver) : medium.maxOutputQuads(solver, particles);
    }

    public GpuPhysics(Solver solver, float radius, float range, float strength, float damping,
                         float cohesion, float alignment, float maxSpeed, float restitution,
                         float friction, int iterations, int neighbors, int columns, float compliance,
                         int worldRadius, float attraction, float vortex, Vec3 wind, float restDensity, boolean entityCollisions,
                         float environment, float waveDrive, @Nullable EventInput onEvent, Lattice lattice,
                         Medium medium) {
        this(solver, radius, range, strength, damping, cohesion, alignment, maxSpeed, restitution, friction,
                iterations, neighbors, columns, compliance, worldRadius, attraction, vortex, wind, restDensity,
                entityCollisions, environment, waveDrive, onEvent, lattice, medium, GpuDynamics.DEFAULT);
    }

    public GpuPhysics withDynamics(GpuDynamics value) {
        return new GpuPhysics(solver, radius, range, strength, damping, cohesion, alignment, maxSpeed, restitution,
                friction, iterations, neighbors, columns, compliance, worldRadius, attraction, vortex, wind, restDensity,
                entityCollisions, environment, waveDrive, onEvent, lattice, medium, value);
    }

    public GpuPhysics withMedium(Medium value) {
        return new GpuPhysics(solver, radius, range, strength, damping, cohesion, alignment, maxSpeed, restitution,
                friction, iterations, neighbors, columns, compliance, worldRadius, attraction, vortex, wind, restDensity,
                entityCollisions, environment, waveDrive, onEvent, lattice, value, dynamics);
    }

    /** Keep the original descriptor for hosts compiled before medium reconstruction. */
    public GpuPhysics(Solver solver, float radius, float range, float strength, float damping,
                         float cohesion, float alignment, float maxSpeed, float restitution,
                         float friction, int iterations, int neighbors, int columns, float compliance,
                         int worldRadius, float attraction, float vortex, Vec3 wind, float restDensity, boolean entityCollisions,
                         float environment, float waveDrive, @Nullable EventInput onEvent, Lattice lattice) {
        this(solver, radius, range, strength, damping, cohesion, alignment, maxSpeed, restitution,
                friction, iterations, neighbors, columns, compliance, worldRadius, attraction, vortex, wind, restDensity,
                entityCollisions, environment, waveDrive, onEvent, lattice, Medium.DEFAULT);
    }

    /** Topology options. Bending uses second neighbours, volume uses a centred cell Jacobian. */
    public record Lattice(float bend, float volume, boolean pinEnd, boolean selfCollision) {
        public static final Lattice FREE = new Lattice(0, 0, false, false);

        public Lattice {
            bounded("bend", bend, 0, 1);
            bounded("volume", volume, 0, 1);
        }
    }

    public GpuPhysics withLattice(Lattice options) {
        return new GpuPhysics(solver, radius, range, strength, damping, cohesion, alignment, maxSpeed, restitution,
                friction, iterations, neighbors, columns, compliance, worldRadius, attraction, vortex, wind, restDensity,
                entityCollisions, environment, waveDrive, onEvent, options, medium, dynamics);
    }

    public int solverSteps() {
        return switch (solver) {
            case BOIDS, BALLISTIC, LIQUID -> 1;
            default -> iterations;
        };
    }

    public static final int MAX_EVENT_DEPTH = 8;

    public enum Trigger { SPAWN, DEATH, COLLISION }

    /** An external source is an explicit host-bound alias, never a global name lookup. */
    public record EventInput(String source, Trigger type, int limit, float inheritVelocity, float minSpeed, boolean external) {
        public EventInput(String source, Trigger type, int limit, float inheritVelocity, float minSpeed) {
            this(source, type, limit, inheritVelocity, minSpeed, false);
        }

        public EventInput {
            if (source == null || source.isBlank() || type == null)
                throw new IllegalArgumentException("on_event requires source and type");
            bounded("on_event.limit", limit, 1, 256);
            bounded("on_event.inherit_velocity", inheritVelocity, -4, 4);
            bounded("on_event.min_speed", minSpeed, 0, 256);
        }
    }

    public GpuPhysics withEvent(@Nullable EventInput input) {
        return new GpuPhysics(solver, radius, range, strength, damping, cohesion, alignment, maxSpeed, restitution,
                friction, iterations, neighbors, columns, compliance, worldRadius, attraction, vortex, wind, restDensity,
                entityCollisions, environment, waveDrive, input, lattice, medium, dynamics);
    }

    public enum Solver {
        BALLISTIC(0), CONTACT(1), BOIDS(2), LIQUID(3), GRANULAR(4), ROPE(5), CLOTH(6),
        SOFT_BODY(7), SHALLOW_WATER(8), SMOKE(9), FIRE(10);
        public final int code;
        Solver(int code) { this.code = code; }
    }

    /** Same starting values as a JSON solver with no optional fields. */
    public static GpuPhysics defaults(Solver solver) {
        return new GpuPhysics(solver, 0.08f, 0.4f, 2, 0.2f, 0.5f, 0.5f, 8, 0.35f,
                0.15f, 2, 24, 8, 0.0001f, 0, 0, 0, Vec3.ZERO, 3, false, 0, 0, null, Lattice.FREE);
    }

    public GpuPhysics {
        if (solver == null || wind == null) throw new IllegalArgumentException("gpu_physics needs solver and wind");
        if (medium == null) throw new IllegalArgumentException("missing medium options");
        dynamics.validate(solver, medium);
        if (medium.resolution() > 0 && solver != Solver.LIQUID && solver != Solver.FIRE && solver != Solver.SMOKE)
            throw new IllegalArgumentException("resolution requires liquid, smoke or fire");
        if (solver == Solver.LIQUID && medium.resolution() > 48)
            throw new IllegalArgumentException("liquid resolution exceeds 48");
        if (solver != Solver.LIQUID && (medium.fraction() != 0 || medium.densityRatio() != 1
                || medium.tension() != 0 || medium.buoyancy() != 0))
            throw new IllegalArgumentException("phase properties require liquid");
        if (lattice == null) throw new IllegalArgumentException("missing lattice options");
        if (lattice.volume() > 0 && solver != Solver.SOFT_BODY)
            throw new IllegalArgumentException("volume requires soft_body");
        if ((lattice.bend() > 0 || lattice.pinEnd()) && solver != Solver.ROPE && solver != Solver.CLOTH)
            throw new IllegalArgumentException("bend and pin_end require rope or cloth");
        if (lattice.selfCollision() && solver != Solver.ROPE && solver != Solver.CLOTH && solver != Solver.SOFT_BODY)
            throw new IllegalArgumentException("self_collision requires a lattice solver");
        if (onEvent != null && solver != Solver.BALLISTIC)
            throw new IllegalArgumentException("on_event needs a ballistic target");
        bounded("radius", radius, 0.001f, 2);
        bounded("range", range, 2 * radius, 16);
        bounded("strength", strength, 0, 200);
        bounded("damping", damping, 0, 20);
        bounded("cohesion", cohesion, 0, 100);
        bounded("alignment", alignment, 0, 100);
        bounded("max_speed", maxSpeed, 0.01f, 256);
        bounded("restitution", restitution, 0, 1);
        bounded("friction", friction, 0, 1);
        bounded("iterations", iterations, 1, 8);
        bounded("neighbors", neighbors, 1, 64);
        bounded("columns", columns, 1, 256);
        bounded("compliance", compliance, 0, 1);
        bounded("world_radius", worldRadius, 0, 4);
        if (entityCollisions && worldRadius == 0)
            throw new IllegalArgumentException("entity_collisions requires world_radius > 0");
        bounded("attraction", attraction, -256, 256);
        bounded("vortex", vortex, -256, 256);
        bounded("wind.x", wind.x, -256, 256);
        bounded("wind.y", wind.y, -256, 256);
        bounded("wind.z", wind.z, -256, 256);
        bounded("environment", environment, 0, 1);
        bounded("wave_drive", waveDrive, 0, 20);
        if (waveDrive > 0 && solver != Solver.SHALLOW_WATER)
            throw new IllegalArgumentException("wave_drive requires shallow_water");
        bounded("rest_density", restDensity, 1, 64);
    }

    private static void bounded(String field, double value, double min, double max) {
        if (!(value >= min && value <= max))
            throw new IllegalArgumentException("gpu_physics." + field + " must be in [" + min + ", " + max + "]");
    }
}
