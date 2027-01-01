package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Edge;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** CPU topology preparation. Schedule jobs on the caller's bounded worker pool. No world or device access. */
public final class ConvexFracture {
    public static final int MAX_BODIES = 64;
    public static final int MAX_TRIANGLES = 32768;
    private static final Point[] AXES = {new Point(1,0,0), new Point(0,1,0), new Point(0,0,1)};

    public enum Profile { BOX, FACETED }

    /** Cut inside a cube of side 2*radius, optionally bevelled by seeded planes. Remainders are pinned. */
    public record Impact(Point point, double radius, int pieces, int cutMaterial, long seed, Profile profile) {
        public Impact(Point point, double radius, int pieces, int cutMaterial, long seed) {
            this(point, radius, pieces, cutMaterial, seed, Profile.BOX);
        }
        public Impact {
            Objects.requireNonNull(profile);
            if (point.maxAbs() > 512 || !(radius >= .001 && radius <= 1024) || pieces < 2
                    || pieces > MAX_BODIES || cutMaterial < 0 || cutMaterial > 65535)
                throw new IllegalArgumentException("Invalid impact position, radius, count or inner material");
        }
    }

    public record Part(ConvexSolid solid, boolean fixed, int level) {
        public Part {
            Objects.requireNonNull(solid);
            if (level < 0 || level > 64) throw new IllegalArgumentException("Fragment depth exceeds 64");
        }
        public Part(ConvexSolid solid, boolean fixed) { this(solid, fixed, 0); }
    }

    public static CompletableFuture<PreparedFragments> cutAsync(ConvexSolid source, Impact impact, Executor executor) {
        return CompletableFuture.supplyAsync(() -> cut(source, impact), executor);
    }

    public static PreparedFragments cut(ConvexSolid source, Impact impact) {
        return new PreparedFragments(partition(source, impact, 0, MAX_BODIES));
    }

    /** Replace one rest-space part. Results have their own GPU lifetime and start in the bind pose. */
    public static CompletableFuture<PreparedFragments> recutAsync(PreparedFragments source, int index,
                                                                 Impact impact, Executor executor) {
        var part = source.parts().get(index);
        if (!source.bonds().isEmpty()) throw new IllegalArgumentException("Remove or remap bonds before recutting");
        return CompletableFuture.supplyAsync(() -> {
            var parts = new ArrayList<>(source.parts());
            parts.remove(index);
            parts.addAll(index, partition(part.solid, impact, part.level, MAX_BODIES - parts.size()));
            return new PreparedFragments(parts).withContactBudget(source.contactBudget());
        }, executor);
    }

    /** Skip cutting when convex shards are supplied by a DCC tool or a host. */
    public static PreparedFragments prefractured(List<Part> parts) { return new PreparedFragments(parts); }

    record Plane(Point normal, double offset) {}

    static List<Plane> boundary(Impact impact) {
        var planes = new ArrayList<Plane>();
        for (Point axis : AXES) for (int sign : new int[]{1, -1}) {
            Point n = axis.mul(sign);
            planes.add(new Plane(n, n.dot(impact.point) + impact.radius));
        }
        if (impact.profile == Profile.FACETED) {
            var random = new SplittableRandom(impact.seed);
            for (int axis = 0; axis < 3; axis++) {
                for (int side = 0; side < 4; side++) {
                    double angle = side * Math.PI * .5 + random.nextDouble(.48, 1.09);
                    Point n = AXES[axis].mul(Math.cos(angle)).add(AXES[(axis+1)%3].mul(Math.sin(angle)))
                            .add(AXES[(axis+2)%3].mul(random.nextDouble(-.18,.18))).unit();
                    planes.add(new Plane(n, n.dot(impact.point) + impact.radius * random.nextDouble(.78, 1.02)));
                }
            }
        }
        return planes;
    }

    private static List<Part> partition(ConvexSolid source, Impact impact, int depth, int budget) {
        if (impact.pieces > budget) throw new IllegalArgumentException("Body budget exceeded");
        var parts = new ArrayList<Part>();
        ConvexSolid core = source;
        for (Plane plane : boundary(impact)) {
            boolean inside = false, outside = false;
            for (Point p : core.points()) {
                double d = plane.normal.dot(p) - plane.offset;
                inside |= d < -ConvexSolid.EPS;
                outside |= d > ConvexSolid.EPS;
            }
            if (!inside) throw new IllegalArgumentException("Impact volume misses the convex source");
            if (!outside) continue;
            if (parts.size() + impact.pieces >= budget)
                throw new IllegalArgumentException("Not enough body slots for pinned remainders");
            var halves = split(core, plane.normal, plane.offset, impact.cutMaterial);
            core = halves[0];
            parts.add(new Part(halves[1], true, depth));
        }
        int fixed = parts.size();
        parts.add(new Part(core, false, depth));
        var rng = new SplittableRandom(impact.seed);
        while (parts.size() < fixed + impact.pieces) {
            int largest = fixed;
            for (int i = fixed + 1; i < parts.size(); i++)
                if (parts.get(i).solid.volume() > parts.get(largest).solid.volume()) largest = i;
            Part parent = parts.get(largest);
            double z = rng.nextDouble(-1, 1), angle = rng.nextDouble(Math.PI * 2);
            double xy = Math.sqrt(1 - z*z);
            Point n = new Point(Math.cos(angle)*xy, Math.sin(angle)*xy, z);
            Point center = parent.solid.center();
            // Every cut intersects the interior. Jitter is measured in local inscribed radii.
            double offset = n.dot(center) + rng.nextDouble(-.36, .36) * parent.solid.innerRadius();
            var halves = split(parent.solid, n, offset, impact.cutMaterial);
            parts.set(largest, new Part(halves[0], false, parent.level + 1));
            parts.add(new Part(halves[1], false, parent.level + 1));
        }
        double total = 0;
        for (Part p : parts) total += p.solid.volume();
        if (Math.abs(total - source.volume()) > 1e-7 * source.volume())
            throw new IllegalArgumentException("Cut volume check failed");
        return parts;
    }

    /** Clip both half-spaces together. Sharing the intersection point prevents cracks along UV seams. */
    private static ConvexSolid[] split(ConvexSolid source, Point n, double offset, int slot) {
        var low = new ArrayList<Face>();
        var high = new ArrayList<Face>();
        var rim = new LinkedHashSet<Point>();
        var intersections = new HashMap<Edge, Point>();
        for (Face face : source.faces()) {
            var a = new ArrayList<Corner>();
            var b = new ArrayList<Corner>();
            var loop = face.corners();
            for (int i = 0; i < loop.size(); i++) {
                Corner p = loop.get(i), q = loop.get((i + 1) % loop.size());
                Point x = p.position(), y = q.position();
                double d = n.dot(x) - offset, e = n.dot(y) - offset;
                int side = classify(d), next = classify(e);
                if (side <= 0) a.add(p);
                if (side >= 0) b.add(p);
                if (side == 0) rim.add(x);
                if (side * next < 0) {
                    double t = d / (d - e);
                    Point position = intersections.get(new Edge(y, x));
                    if (position == null) {
                        position = x.add(y.sub(x).mul(t));
                        intersections.put(new Edge(x, y), position);
                    }
                    Corner seam = new Corner(position, p.u() + t*(q.u()-p.u()), p.v() + t*(q.v()-p.v()));
                    a.add(seam);
                    b.add(seam);
                    rim.add(position);
                }
            }
            if (a.size() >= 3) low.add(new Face(a, face.material(), face.interior()));
            if (b.size() >= 3) high.add(new Face(b, face.material(), face.interior()));
        }
        var ring = new ArrayList<>(rim);
        if (ring.size() < 3) throw new IllegalArgumentException("Degenerate cut rim");
        Point center = ConvexSolid.average(ring);
        Point u = n.cross(Math.abs(n.x()) < .8 ? AXES[0] : AXES[1]).unit();
        Point v = n.cross(u);
        ring.sort(Comparator.comparingDouble(p -> Math.atan2(v.dot(p.sub(center)), u.dot(p.sub(center)))));
        var cap = new ArrayList<Corner>();
        for (Point p : ring) cap.add(new Corner(p, u.dot(p), v.dot(p)));
        low.add(new Face(cap, slot, true));
        Collections.reverse(cap);
        high.add(new Face(cap, slot, true));
        return new ConvexSolid[]{new ConvexSolid(low, source.density()), new ConvexSolid(high, source.density())};
    }

    private static int classify(double d) { return d > ConvexSolid.EPS ? 1 : d < -ConvexSolid.EPS ? -1 : 0; }

    private ConvexFracture() {}
}
