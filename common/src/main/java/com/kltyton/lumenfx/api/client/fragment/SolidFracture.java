package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Impact;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Edge;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments.Fragment;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments.Bond;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.SplittableRandom;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Bounded rest-space cuts for manifold solids, including concave shells and through holes. */
public final class SolidFracture {
    public record Section(List<ClosedSolid> negative, List<ClosedSolid> positive) {
        public Section {
            negative = List.copyOf(negative);
            positive = List.copyOf(positive);
        }
    }

    /** Split at dot(normal.unit(), p) == offset. A tangent returns an empty side, never a thin fake shard. */
    public static Section section(ClosedSolid source, Point normal, double offset, int material) {
        if (!Double.isFinite(offset) || material < 0 || material > 65535)
            throw new IllegalArgumentException("Invalid plane offset or cut material");
        Point n = normal.unit();
        boolean negative = false, positive = false;
        for (Point p : source.points()) {
            int side = classify(n.dot(p) - offset);
            negative |= side < 0;
            positive |= side > 0;
        }
        if (!positive) return new Section(List.of(source), List.of());
        if (!negative) return new Section(List.of(), List.of(source));
        var low = new ArrayList<Face>();
        var high = new ArrayList<Face>();
        var intersections = new HashMap<Edge, Point>();
        for (Face face : source.faces()) {
            var a = new ArrayList<Corner>();
            var b = new ArrayList<Corner>();
            var loop = face.corners();
            boolean below = false, above = false;
            for (int i = 0; i < loop.size(); i++) {
                Corner p = loop.get(i), q = loop.get((i + 1) % loop.size());
                Point x = p.position(), y = q.position();
                double d = n.dot(x) - offset, e = n.dot(y) - offset;
                int side = classify(d);
                below |= side < 0;
                above |= side > 0;
                if (side <= 0) a.add(p);
                if (side >= 0) b.add(p);
                if (side * classify(e) < 0) {
                    double t = d / (d - e);
                    Point position = intersections.get(new Edge(y,x));
                    if (position == null) {
                        position = x.add(y.sub(x).mul(t));
                        intersections.put(new Edge(x,y), position);
                    }
                    // Edge positions are shared. UVs are interpolated independently across seams.
                    Corner seam = new Corner(position, p.u() + t*(q.u()-p.u()), p.v() + t*(q.v()-p.v()));
                    a.add(seam);
                    b.add(seam);
                }
            }
            if (below) low.add(above ? new Face(a, face.material(), face.interior()) : face);
            if (above) high.add(below ? new Face(b, face.material(), face.interior()) : face);
            if (!below && !above) (face.normal().dot(n) > 0 ? low : high).add(face);
        }
        SectionCap.fill(low, high, n, offset, material);
        var result = new Section(ClosedSolid.components(low, source.density()),
                ClosedSolid.components(high, source.density()));
        limit(result.negative.size() + result.positive.size());
        double volume = 0;
        Point first = Point.ZERO;
        for (var side : List.of(result.negative, result.positive)) for (var body : side) {
            volume += body.volume();
            first = first.add(body.center().sub(source.center()).mul(body.volume()));
        }
        if (Math.abs(volume - source.volume()) > 1e-7 * source.volume()
                || first.maxAbs() > 1e-6 * source.volume())
            throw new IllegalArgumentException("Section failed volume or centroid conservation");
        return result;
    }

    private static int classify(double d) {
        return d > ConvexSolid.EPS ? 1 : d < -ConvexSolid.EPS ? -1 : 0;
    }

    public static PreparedFragments prefractured(List<Fragment> fragments) {
        return PreparedFragments.of(fragments);
    }

    public static CompletableFuture<PreparedFragments> cutAsync(List<ClosedSolid> source,
                                                                  Impact impact, Executor workers) {
        var snapshot = List.copyOf(source);
        return CompletableFuture.supplyAsync(() -> cut(snapshot, impact), workers);
    }

    public static CompletableFuture<PreparedFragments> cutAsync(ClosedSolid source,
                                                                  Impact impact, Executor workers) {
        return cutAsync(List.of(source), impact, workers);
    }

    public static PreparedFragments cut(ClosedSolid source, Impact impact) {
        return cut(List.of(source), impact);
    }

    /** Impact.pieces specifies a minimum. A through-cut can produce more than two connected components. */
    public static PreparedFragments cut(List<ClosedSolid> source, Impact impact) {
        return PreparedFragments.of(partition(List.copyOf(source), impact, 0, 0));
    }

    /** Immutable replacement recipe. Only the GPU instance provides the live pose at installation time. */
    public static final class MovingCut {
        private final PreparedFragments source, replacement;
        private final int index;

        private MovingCut(PreparedFragments source, PreparedFragments replacement, int index) {
            this.source = source;
            this.replacement = replacement;
            this.index = index;
        }

        public PreparedFragments source() { return source; }
        public PreparedFragments replacement() { return replacement; }
        public int index() { return index; }
        public int childCount() { return replacement.fragments().size() + 1 - source.fragments().size(); }
    }

    /**
     * Partition one moving body in bind coordinates. Every remainder remains dynamic. Constraints
     * incident to that body are severed, unrelated links are remapped without changing their state.
     */
    public static CompletableFuture<MovingCut> recutMovingAsync(PreparedFragments source, int index,
                                                               Impact impact, Executor workers) {
        Fragment old = source.fragments().get(index);
        if (old.fixed()) throw new IllegalArgumentException("Use rest-space recut for a fixed parent");
        if (old.solid() instanceof TriangleShell) throw new IllegalArgumentException("Only closed volumes may be cut");
        return CompletableFuture.supplyAsync(() -> {
            FragmentSolid solid = old.solid();
            ClosedSolid shell = solid instanceof ClosedSolid s ? s : ClosedSolid.of(solid.faces(), solid.density());
            var children = partition(List.of(shell), impact, old.level(), source.fragments().size() - 1);
            var merged = new ArrayList<>(source.fragments());
            merged.remove(index);
            int next = index;
            for (var piece : children)
                merged.add(next++, new Fragment(piece.solid(), false, Math.max(old.level()+1, piece.level())));
            int shift = children.size() - 1;
            var links = new ArrayList<Bond>();
            for (var b : source.bonds()) {
                if (b.parent() == index || b.child() == index) continue;
                int parent = b.parent() > index ? b.parent()+shift : b.parent();
                int child = b.child() > index ? b.child()+shift : b.child();
                links.add(new Bond(parent, child, b.breakImpulse(), b.stiffness()));
            }
            var data = PreparedFragments.of(merged, source.contactBudget());
            return new MovingCut(source, links.isEmpty() ? data : data.withBonds(links), index);
        }, workers);
    }

    /** Replace a rest-space fragment. Build new bonds after the topology change, before uploading. */
    public static CompletableFuture<PreparedFragments> recutAsync(PreparedFragments source, int index,
                                                                  Impact impact, Executor workers) {
        var selected = source.fragments().get(index);
        if (selected.solid() instanceof TriangleShell) throw new IllegalArgumentException("Only closed volumes may be cut");
        if (!source.bonds().isEmpty()) throw new IllegalArgumentException("Remove or remap bonds before recutting");
        return CompletableFuture.supplyAsync(() -> {
            var result = new ArrayList<>(source.fragments());
            result.remove(index);
            FragmentSolid solid = selected.solid();
            ClosedSolid shell = solid instanceof ClosedSolid s ? s : ClosedSolid.of(solid.faces(), solid.density());
            result.addAll(index, partition(List.of(shell), impact, selected.level(), result.size()));
            return PreparedFragments.of(result, source.contactBudget());
        }, workers);
    }

    private static void limit(int count) {
        if (count > ConvexFracture.MAX_BODIES) throw new IllegalArgumentException("Fragment body budget exceeded");
    }

    private record Active(ClosedSolid shell, int depth) {}

    private static List<Fragment> partition(List<ClosedSolid> source, Impact hit, int depth, int reserved) {
        limit(reserved + Math.max(source.size(), hit.pieces()));
        if (source.stream().mapToLong(s -> s.faces().size()).sum() > ClosedSolid.MAX_FACES)
            throw new IllegalArgumentException("Impact input exceeds 4096 faces");
        var fixed = new ArrayList<Fragment>();
        var core = source;
        for (var plane : ConvexFracture.boundary(hit)) {
            var next = new ArrayList<ClosedSolid>();
            for (var body : core) {
                var pieces = section(body, plane.normal(), plane.offset(), hit.cutMaterial());
                next.addAll(pieces.negative);
                for (var rest : pieces.positive) fixed.add(new Fragment(rest, true, depth));
                limit(reserved + fixed.size() + Math.max(next.size(), hit.pieces()));
            }
            if (next.isEmpty()) throw new IllegalArgumentException("Impact volume misses the source");
            core = next;
        }
        var active = new ArrayList<Active>();
        for (var body : core) active.add(new Active(body, depth));
        var rng = new SplittableRandom(hit.seed());
        while (active.size() < hit.pieces()) {
            int largest = 0;
            for (int i = 1; i < active.size(); i++)
                if (active.get(i).shell.volume() > active.get(largest).shell.volume()) largest = i;
            var parent = active.remove(largest);
            if (parent.depth >= 64) throw new IllegalArgumentException("Fragment depth exceeds 64");
            double z = rng.nextDouble(-1, 1), angle = rng.nextDouble(2 * Math.PI), r = Math.sqrt(1 - z*z);
            Point n = new Point(Math.cos(angle)*r, Math.sin(angle)*r, z);
            double lo = Double.POSITIVE_INFINITY, hi = Double.NEGATIVE_INFINITY;
            for (var p : parent.shell.points()) {
                double t = n.dot(p);
                lo = Math.min(lo, t);
                hi = Math.max(hi, t);
            }
            // An interior projection hits the connected body even if its centroid sits in a hole.
            double offset = lo + (hi - lo) * rng.nextDouble(.38, .62);
            var halves = section(parent.shell, n, offset, hit.cutMaterial());
            if (halves.negative.isEmpty() || halves.positive.isEmpty())
                throw new IllegalArgumentException("Cannot subdivide a vanishingly thin body");
            for (var side : List.of(halves.negative, halves.positive))
                for (var body : side) active.add(new Active(body, parent.depth + 1));
            limit(reserved + fixed.size() + active.size());
        }
        for (var a : active) fixed.add(new Fragment(a.shell, false, a.depth));
        return List.copyOf(fixed);
    }

    private SolidFracture() {}
}
