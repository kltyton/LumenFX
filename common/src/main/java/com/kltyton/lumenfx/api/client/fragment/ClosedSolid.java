package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Edge;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Inertia;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * One connected solid, with optional enclosed voids, handles and re-entrant edges.
 * Supply non-self-intersecting geometry with outward winding and welded positions. UVs may split.
 * Faces are simple planar polygons. Cavity normals point into the void. Shells must not intersect.
 */
public final class ClosedSolid implements FragmentSolid {
    public static final int MAX_FACES = 4096;
    public static final int MAX_EDGES = 16384;
    private final List<Face> faces;
    private final List<Point> points;
    private final double density;
    private final ConvexSolid.Measures measures;

    ClosedSolid(List<Face> shell, double density) {
        faces = List.copyOf(shell);
        var unique = new LinkedHashSet<Point>();
        for (var face : faces) for (Corner c : face.corners()) unique.add(c.position());
        points = List.copyOf(unique);
        this.density = density;
        measures = ConvexSolid.measure(points, faces, density, false);
    }

    public static ClosedSolid of(List<Face> faces, double density) {
        var pieces = components(faces, density);
        if (pieces.size() != 1) throw new IllegalArgumentException("Use components() for separate shells");
        return pieces.get(0);
    }

    /** LFMesh material slots follow section order. Separate material islands become independent bodies. */
    public static List<ClosedSolid> fromMesh(StaticMeshGeometry mesh, double blocksPerUnit, double density) {
        return components(ConvexSolid.meshFaces(mesh, blocksPerUnit, MAX_FACES), density);
    }

    /** Separate material islands by connectivity and containment. Reject open seams and incorrect winding. */
    public static List<ClosedSolid> components(List<Face> polygons, double density) {
        if (polygons.size() < 4 || polygons.size() > MAX_FACES || !(density >= .001 && density <= 1e6))
            throw new IllegalArgumentException("Expected 4–4096 faces and density in [0.001, 1e6]");
        var input = SectionCap.planarFaces(polygons);
        var owner = new HashMap<Edge, Integer>();
        var fans = new HashMap<Point, HashMap<Point, Point>>();
        for (int index = 0; index < input.size(); index++) {
            var loop = input.get(index).corners();
            var seen = new HashSet<Point>();
            for (int i = 0, count = loop.size(); i < count; i++) {
                Point a = loop.get(i).position(), b = loop.get((i + 1) % count).position();
                Point prev = loop.get((i + count - 1) % count).position();
                if (!seen.add(a) || a.sub(b).length() <= ConvexSolid.EPS
                        || owner.put(new Edge(a, b), index) != null
                        || fans.computeIfAbsent(a, ignored -> new HashMap<>()).put(prev, b) != null)
                    throw new IllegalArgumentException("Repeated corner, zero edge or non-manifold edge at " + a);
                if (owner.size() > MAX_EDGES) throw new IllegalArgumentException("Half-edge budget exceeded");
            }
        }
        // Edge twins alone would still accept two shells touching at a single vertex.
        for (var entry : fans.entrySet()) {
            var fan = entry.getValue();
            Point first = fan.keySet().iterator().next(), cursor = first;
            int count = 0;
            do {
                cursor = fan.get(cursor);
                if (cursor == null || ++count > fan.size())
                    throw new IllegalArgumentException("Unwelded or inconsistently wound edge at " + entry.getKey());
            } while (!cursor.equals(first));
            if (count != fan.size()) throw new IllegalArgumentException("Pinched vertex at " + entry.getKey());
        }

        var shells = new ArrayList<List<Face>>();
        var queue = new ArrayDeque<Integer>();
        var visited = new boolean[input.size()];
        for (int i = 0; i < input.size(); i++) {
            if (visited[i]) continue;
            if (shells.size() >= ConvexFracture.MAX_BODIES) throw new IllegalArgumentException("Too many shells");
            queue.add(i);
            visited[i] = true;
            var shell = new ArrayList<Face>();
            while (!queue.isEmpty()) {
                var face = input.get(queue.removeFirst());
                shell.add(face);
                var loop = face.corners();
                for (int j = 0; j < loop.size(); j++) {
                    Point a = loop.get(j).position(), b = loop.get((j + 1) % loop.size()).position();
                    Integer twin = owner.get(new Edge(b, a));
                    if (twin == null) throw new IllegalArgumentException("Open edge at " + a);
                    if (!visited[twin]) {
                        visited[twin] = true;
                        queue.addLast(twin);
                    }
                }
            }
            shells.add(shell);
        }
        if (shells.size() == 1) return List.of(new ClosedSolid(shells.get(0), density));
        return ShellNesting.combine(shells, density);
    }

    @Override public List<Face> faces() { return faces; }
    @Override public List<Point> points() { return points; }
    @Override public Point center() { return measures.center(); }
    @Override public Inertia inertia() { return measures.inertia(); }
    @Override public double volume() { return measures.volume(); }
    @Override public double density() { return density; }
}
