package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Constrained planar triangulation. Leave the material on the left of every directed frontier edge. */
final class SectionCap {
    private static final double AREA_EPS = 1e-12;
    private static final int MAX_RIM = 512;
    private record Segment(Corner a, Corner b) {
        Segment reversed() { return new Segment(b, a); }
    }
    private final Map<Point, Corner> projected = new HashMap<>();
    private final LinkedHashSet<Segment> front = new LinkedHashSet<>();
    private final Point u, v;
    private int remaining = 8_000_000;

    private SectionCap(Point n) {
        u = n.cross(Math.abs(n.x()) < .8 ? new Point(1,0,0) : new Point(0,1,0)).unit();
        v = n.cross(u);
    }

    /** Preserve original wedge UVs when a simple concave input polygon needs splitting. */
    static List<Face> planarFaces(List<Face> source) {
        var result = new ArrayList<Face>(source.size());
        int budget = 8_000_000;
        for (var face : source) {
            var loop = face.corners();
            int n = loop.size();
            boolean split = false;
            if (n > 3) {
                Point normal = face.normal(), origin = loop.get(0).position();
                for (int i=0; i<n; i++) {
                    Point a = loop.get(i).position(), b = loop.get((i+1)%n).position(), c = loop.get((i+2)%n).position();
                    if (Math.abs(normal.dot(a.sub(origin))) > ConvexSolid.EPS)
                        throw new IllegalArgumentException("Non-planar polygon");
                    split |= normal.dot(b.sub(a).cross(c.sub(b))) < -AREA_EPS;
                }
                if (split) {
                    var cap = new SectionCap(normal);
                    cap.remaining = budget;
                    var original = new HashMap<Point, Corner>();
                    for (int i=0; i<n; i++) {
                        Corner a = loop.get(i), b = loop.get((i+1)%n);
                        if (original.put(a.position(), a) != null)
                            throw new IllegalArgumentException("Repeated polygon corner");
                        cap.front.add(new Segment(cap.corner(a.position()), cap.corner(b.position())));
                    }
                    var triangles = new ArrayList<Face>();
                    cap.triangulate(triangles, new ArrayList<>(), face.material());
                    if (triangles.size() != n-2) throw new IllegalArgumentException("Invalid simple polygon");
                    for (var triangle : triangles) {
                        var c = triangle.corners();
                        result.add(new Face(List.of(original.get(c.get(0).position()), original.get(c.get(1).position()),
                                original.get(c.get(2).position())), face.material(), face.interior()));
                    }
                    budget = cap.remaining;
                }
            }
            if (!split) result.add(face);
            if (result.size() > ClosedSolid.MAX_FACES)
                throw new IllegalArgumentException("Face budget exceeded after triangulation");
        }
        return List.copyOf(result);
    }

    static void fill(List<Face> low, List<Face> high, Point n, double offset, int slot) {
        var cap = new SectionCap(n);
        cap.collect(low, n, offset);
        var opposite = new SectionCap(n);
        opposite.collect(high, n, offset);
        if (cap.front.size() < 3 || cap.front.size() != opposite.front.size())
            throw new IllegalArgumentException("Degenerate or unmatched section");
        for (var e : cap.front) if (!opposite.front.contains(e.reversed()))
            throw new IllegalArgumentException("Non-complementary section at " + e.a.position());
        cap.triangulate(low, high, slot);
    }

    private Corner corner(Point p) {
        return projected.computeIfAbsent(p, q -> new Corner(q, u.dot(q), v.dot(q)));
    }

    private void collect(List<Face> side, Point n, double offset) {
        for (Face face : side) {
            var loop = face.corners();
            for (int i = 0; i < loop.size(); i++) {
                Point a = loop.get(i).position(), b = loop.get((i + 1) % loop.size()).position();
                if (Math.abs(n.dot(a) - offset) <= ConvexSolid.EPS
                        && Math.abs(n.dot(b) - offset) <= ConvexSolid.EPS)
                    toggle(new Segment(corner(a), corner(b)));
            }
        }
        if (front.size() > MAX_RIM) throw new IllegalArgumentException("Section exceeds 512 boundary segments");
        var outgoing = new HashMap<Corner, Corner>();
        var incoming = new LinkedHashSet<Corner>();
        for (var e : front) if (outgoing.put(e.a, e.b) != null || !incoming.add(e.b))
            throw new IllegalArgumentException("Plane touches a branching rim. Offset the cut slightly");
        if (!outgoing.keySet().equals(incoming))
            throw new IllegalArgumentException("Open section boundary");
    }

    private void toggle(Segment e) {
        if (!front.remove(e) && !front.add(e.reversed()))
            throw new IllegalArgumentException("Overlapping or inconsistent section edge");
    }

    private static double orient(Corner a, Corner b, Corner c) {
        return (b.u() - a.u()) * (c.v() - a.v()) - (b.v() - a.v()) * (c.u() - a.u());
    }

    private static double squaredDistance(Corner a, Corner b) {
        double x = b.u() - a.u(), y = b.v() - a.v();
        return x*x + y*y;
    }

    private static boolean crosses(Corner a, Corner b, Segment e) {
        if (e.a == a || e.b == a || e.a == b || e.b == b) return false;
        double x = orient(a,b,e.a), y = orient(a,b,e.b);
        if (x > AREA_EPS && y > AREA_EPS || x < -AREA_EPS && y < -AREA_EPS) return false;
        x = orient(e.a,e.b,a);
        y = orient(e.a,e.b,b);
        if (x > AREA_EPS && y > AREA_EPS || x < -AREA_EPS && y < -AREA_EPS) return false;
        return Math.max(a.u(),b.u()) >= Math.min(e.a.u(),e.b.u())
                && Math.min(a.u(),b.u()) <= Math.max(e.a.u(),e.b.u())
                && Math.max(a.v(),b.v()) >= Math.min(e.a.v(),e.b.v())
                && Math.min(a.v(),b.v()) <= Math.max(e.a.v(),e.b.v());
    }

    static void checkSimple(List<Corner> loop) {
        for (int i = 0; i < loop.size(); i++)
            for (int j = i + 2; j < loop.size(); j++)
                if (crosses(loop.get(i), loop.get((i+1)%loop.size()),
                        new Segment(loop.get(j), loop.get((j+1)%loop.size()))))
                    throw new IllegalArgumentException("Self-intersecting hole boundary");
    }

    private void spend() {
        if (--remaining < 0) throw new IllegalArgumentException("Section work budget exceeded. Prefracture offline");
    }

    private boolean visible(Corner a, Corner b, Corner c, List<Corner> points) {
        if (front.contains(new Segment(c,b)) || front.contains(new Segment(a,c))) return false;
        // Preserve collinear boundary subdivisions as well as the vertices of inner rings.
        for (Corner p : points) {
            spend();
            if (p != a && p != b && p != c && orient(a,b,p) >= -AREA_EPS
                    && orient(b,c,p) >= -AREA_EPS && orient(c,a,p) >= -AREA_EPS) return false;
        }
        for (Segment e : front) {
            spend();
            if (crosses(b,c,e) || crosses(c,a,e)) return false;
        }
        return true;
    }

    private void triangulate(List<Face> low, List<Face> high, int slot) {
        // No global polar sort. Each consumed triangle advances the frontier; bridges to an
        // inner ring join two boundaries naturally. A disjoint island keeps its own frontier.
        var unique = new LinkedHashSet<Corner>();
        for (Segment e : front) unique.add(e.a);
        var points = new ArrayList<>(unique);
        int limit = points.size() * 2;
        while (!front.isEmpty()) {
            if (--limit < 0) throw new IllegalArgumentException("Section failed to converge");
            Segment base = front.iterator().next();
            Corner a = base.a, b = base.b, selected = null;
            double best = Double.POSITIVE_INFINITY;
            for (Corner c : points) {
                spend();
                if (orient(a,b,c) <= AREA_EPS) continue;
                double score = squaredDistance(a,c) + squaredDistance(b,c);
                if (score < best && visible(a,b,c,points)) {
                    selected = c;
                    best = score;
                }
            }
            if (selected == null) throw new IllegalArgumentException("No valid cap triangle at " + a.position());
            low.add(new Face(List.of(a,b,selected), slot, true));
            high.add(new Face(List.of(selected,b,a), slot, true));
            toggle(base);
            toggle(new Segment(b, selected));
            toggle(new Segment(selected, a));
        }
    }
}
