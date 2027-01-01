package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Edge;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;

/** Opt-in, bounded repair of seams, inconsistent winding and small planar openings. Never mutates input. */
public final class SolidRepair {
    /** Zero weld distance preserves exact positions. Zero maxHoles disables all boundary filling. */
    public record Options(double weldDistance, double maxHoleDiameter, int maxHoleEdges,
                          int maxHoles, int fillMaterial) {
        public Options {
            if (!(weldDistance == 0 || weldDistance >= 1e-8 && weldDistance <= .1)
                    || !(maxHoleDiameter >= 0 && maxHoleDiameter <= 2)
                    || maxHoleEdges < 3 || maxHoleEdges > 64 || maxHoles < 0 || maxHoles > 32
                    || fillMaterial < 0 || fillMaterial > 65535)
                throw new IllegalArgumentException("Repair distance, hole limits or material out of range");
        }
    }

    public record Report(List<ClosedSolid> solids, int weldedPositions, int flippedFaces, int filledHoles) {
        public Report { solids = List.copyOf(solids); }
    }

    public static Report fromMesh(StaticMeshGeometry mesh, double scale, double density, Options options) {
        return repair(ConvexSolid.meshFaces(mesh, scale, ClosedSolid.MAX_FACES), density, options);
    }

    private record Cell(long x, long y, long z) {}
    private record Neighbor(int index, boolean oppositeFlip) {}
    private record Use(int face, Edge edge) {}

    private static final class Welder {
        final double distance;
        final HashMap<Cell, List<Point>> grid = new HashMap<>();
        final HashMap<Point, Point> canonical = new HashMap<>();
        int changes;
        Welder(double distance) { this.distance = distance; }

        Point weld(Point p) {
            if (distance == 0) return p;
            Point known = canonical.get(p);
            if (known != null) return known;
            long x = (long) Math.floor(p.x()/distance), y = (long) Math.floor(p.y()/distance);
            long z = (long) Math.floor(p.z()/distance);
            Point match = null;
            for (long i=x-1; i<=x+1; i++) for (long j=y-1; j<=y+1; j++) for (long k=z-1; k<=z+1; k++) {
                var bucket = grid.get(new Cell(i,j,k));
                if (bucket == null) continue;
                for (Point q : bucket) {
                    if (p.sub(q).length() > distance) continue;
                    if (match != null) throw new IllegalArgumentException("Ambiguous weld at " + p);
                    match = q;
                }
            }
            if (match == null) {
                match = p;
                grid.computeIfAbsent(new Cell(x,y,z), ignored -> new ArrayList<>()).add(p);
            } else changes++;
            canonical.put(p, match);
            return match;
        }
    }

    /** Run on a topology worker. Every proposed repair must pass the strict closed-shell importer. */
    public static Report repair(List<Face> input, double density, Options options) {
        if (input.size() < 3 || input.size() > ClosedSolid.MAX_FACES || !(density >= .001 && density <= 1e6))
            throw new IllegalArgumentException("Invalid repair source or density");
        var welder = new Welder(options.weldDistance);
        var faces = new ArrayList<Face>();
        var neighbors = new ArrayList<List<Neighbor>>();
        var open = new LinkedHashMap<Edge, Use>();
        var used = new HashSet<Edge>();
        int edges = 0;
        for (var face : input) {
            var loop = new ArrayList<Corner>();
            var seen = new HashSet<Point>();
            int id = faces.size();
            neighbors.add(new ArrayList<>());
            for (var c : face.corners()) {
                if (++edges > ClosedSolid.MAX_EDGES) throw new IllegalArgumentException("Repair edge budget exceeded");
                Point p = welder.weld(c.position());
                if (!seen.add(p)) throw new IllegalArgumentException("Weld collapses face " + id);
                loop.add(new Corner(p, c.u(), c.v()));
            }
            faces.add(new Face(loop, face.material(), face.interior()));
            for (int k = 0; k < loop.size(); k++) {
                Point a = loop.get(k).position(), b = loop.get((k + 1) % loop.size()).position();
                Edge e = new Edge(a,b), reverse = new Edge(b,a);
                if (used.contains(e)) throw new IllegalArgumentException("Non-manifold repair edge at " + a);
                Use other = open.remove(e);
                boolean flip = other != null;
                if (!flip) other = open.remove(reverse);
                if (other == null) {
                    open.put(e, new Use(id,e));
                } else {
                    used.add(e);
                    used.add(reverse);
                    neighbors.get(id).add(new Neighbor(other.face, flip));
                    neighbors.get(other.face).add(new Neighbor(id, flip));
                }
            }
        }

        int[] group = new int[faces.size()];
        boolean[] flip = new boolean[faces.size()];
        var shells = new ArrayList<List<Face>>();
        var queue = new ArrayDeque<Integer>();
        for (int start = 0; start < faces.size(); start++) {
            if (group[start] != 0) continue;
            if (shells.size() >= ConvexFracture.MAX_BODIES) throw new IllegalArgumentException("Too many repair shells");
            var shell = new ArrayList<Face>();
            shells.add(shell);
            group[start] = shells.size();
            queue.add(start);
            while (!queue.isEmpty()) {
                int id = queue.remove();
                Face f = faces.get(id);
                shell.add(flip[id] ? reversed(f) : f);
                for (var link : neighbors.get(id)) {
                    int next = link.index;
                    boolean inverted = flip[id] ^ link.oppositeFlip;
                    if (group[next] != 0) {
                        if (flip[next] != inverted) throw new IllegalArgumentException("Non-orientable shell");
                        continue;
                    }
                    group[next] = group[id];
                    flip[next] = inverted;
                    queue.add(next);
                }
            }
        }

        if (open.size() > options.maxHoles * options.maxHoleEdges)
            throw new IllegalArgumentException("Open edges exceed hole repair budget");
        var outgoing = new LinkedHashMap<Point, Use>();
        var incoming = new HashSet<Point>();
        for (var edge : open.values()) {
            var e = edge.edge;
            if (!flip[edge.face]) e = new Edge(e.b(), e.a());
            if (outgoing.put(e.a(), new Use(edge.face,e)) != null || !incoming.add(e.b()))
                throw new IllegalArgumentException("Branched repair boundary");
        }
        int holes = 0;
        while (!outgoing.isEmpty()) {
            if (++holes > options.maxHoles) throw new IllegalArgumentException("Too many open loops");
            Point first = outgoing.keySet().iterator().next(), p = first;
            int shell = group[outgoing.get(first).face];
            var ring = new ArrayList<Point>();
            do {
                var edge = outgoing.remove(p);
                if (edge == null || group[edge.face] != shell || ring.size() >= options.maxHoleEdges)
                    throw new IllegalArgumentException("Invalid or oversized hole boundary");
                for (var q : ring) if (p.sub(q).length() > options.maxHoleDiameter)
                    throw new IllegalArgumentException("Hole exceeds maximum diameter");
                ring.add(p);
                p = edge.edge.b();
            } while (!p.equals(first));
            shells.get(shell - 1).add(fill(ring, options.fillMaterial));
        }
        if (faces.size() + holes > ClosedSolid.MAX_FACES) throw new IllegalArgumentException("Repair face budget exceeded");
        var inverted = ShellNesting.reversed(shells);
        int flipped = 0;
        for (int i = 0; i < flip.length; i++) if (flip[i] ^ inverted[group[i]-1]) flipped++;
        var result = new ArrayList<Face>();
        for (int i = 0; i < shells.size(); i++)
            for (var face : shells.get(i)) result.add(inverted[i] ? reversed(face) : face);
        return new Report(ClosedSolid.components(result, density), welder.changes, flipped, holes);
    }

    private static Face reversed(Face f) {
        var corners = new ArrayList<>(f.corners());
        Collections.reverse(corners);
        return new Face(corners, f.material(), f.interior());
    }

    private static Face fill(List<Point> ring, int slot) {
        Point first = ring.get(0), sum = Point.ZERO;
        for (int i = 2; i < ring.size(); i++)
            sum = sum.add(ring.get(i-1).sub(first).cross(ring.get(i).sub(first)));
        Point n = sum.unit(), u = ring.get(1).sub(first).unit(), v = n.cross(u);
        var loop = new ArrayList<Corner>();
        for (var p : ring) {
            var local = p.sub(first);
            if (Math.abs(local.dot(n)) > ConvexSolid.EPS)
                throw new IllegalArgumentException("Cannot fill a non-planar opening");
            loop.add(new Corner(p, u.dot(local), v.dot(local)));
        }
        SectionCap.checkSimple(loop);
        return new Face(loop, slot, true);
    }

    private SolidRepair() {}
}
