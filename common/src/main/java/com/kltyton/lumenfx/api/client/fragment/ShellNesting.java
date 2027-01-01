package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import java.util.ArrayList;
import java.util.List;

/** Nonintersecting, consistently oriented components. Voids subtract from signed mass and inertia. */
final class ShellNesting {
    private ShellNesting() {}

    private static final class Shell {
        final List<Face> faces;
        final Point witness;
        final double volume;
        double x0, y0, z0, x1, y1, z1;

        Shell(List<Face> faces) {
            this.faces = faces;
            witness = faces.get(0).corners().get(0).position();
            x0 = x1 = witness.x();
            y0 = y1 = witness.y();
            z0 = z1 = witness.z();
            double six = 0;
            for (Face f : faces) {
                var loop = f.corners();
                for (var vertex : loop) {
                    Point p = vertex.position();
                    x0 = Math.min(x0, p.x()); x1 = Math.max(x1, p.x());
                    y0 = Math.min(y0, p.y()); y1 = Math.max(y1, p.y());
                    z0 = Math.min(z0, p.z()); z1 = Math.max(z1, p.z());
                }
                Point a = loop.get(0).position().sub(witness);
                for (int i=2; i<loop.size(); i++) {
                    Point b = loop.get(i-1).position().sub(witness), c = loop.get(i).position().sub(witness);
                    six += a.dot(b.cross(c));
                }
            }
            volume = six / 6;
            if (Math.abs(volume) <= 1e-10) throw new IllegalArgumentException("Degenerate boundary shell");
        }

        boolean contains(Shell other) {
            if (other.x0 < x0 || other.y0 < y0 || other.z0 < z0
                    || other.x1 > x1 || other.y1 > y1 || other.z1 > z1) return false;
            // A vertex on the other component is a valid witness even when its centroid
            // lies outside a concave shell. Solid angles avoid edge/vertex ray tie breaking.
            double angle = 0;
            for (Face face : faces) {
                var loop = face.corners();
                Point a = loop.get(0).position().sub(other.witness);
                double la = a.length();
                for (int k=2; k<loop.size(); k++) {
                    Point b = loop.get(k-1).position().sub(other.witness), c = loop.get(k).position().sub(other.witness);
                    double lb = b.length(), lc = c.length();
                    double det = a.dot(b.cross(c));
                    if (det != 0) angle += 2 * Math.atan2(det, la*lb*lc + a.dot(b)*lc + b.dot(c)*la + c.dot(a)*lb);
                }
            }
            if (Math.abs(angle) < 1e-5) return false;
            if (Math.abs(Math.abs(angle) - 4*Math.PI) < 1e-5) return true;
            throw new IllegalArgumentException("Ambiguous shell containment");
        }
    }

    private static int[] parents(List<Shell> shells) {
        int[] parent = new int[shells.size()];
        for (int i=0; i<shells.size(); i++) {
            var inner = shells.get(i);
            int nearest = -1;
            for (int k=0; k<shells.size(); k++) {
                if (i == k) continue;
                var outer = shells.get(k);
                if (Math.abs(outer.volume) <= Math.abs(inner.volume)) continue;
                if (nearest >= 0 && Math.abs(outer.volume) >= Math.abs(shells.get(nearest).volume)) continue;
                if (outer.contains(inner)) nearest = k;
            }
            parent[i] = nearest;
        }
        return parent;
    }

    /** Used only by the explicit repair path. Strict imports still reject wrong winding. */
    static boolean[] reversed(List<List<Face>> components) {
        var shells = components.stream().map(Shell::new).toList();
        var parent = parents(shells);
        var flip = new boolean[parent.length];
        for (int i = 0; i < parent.length; i++) {
            flip[i] = shells.get(i).volume < 0;
            for (int p = parent[i]; p >= 0; p = parent[p]) flip[i] = !flip[i];
        }
        return flip;
    }

    static List<ClosedSolid> combine(List<List<Face>> components, double density) {
        var shells = components.stream().map(Shell::new).toList();
        int[] parent = parents(shells);
        for (int i = 0; i < parent.length; i++)
            if ((shells.get(i).volume < 0) != (parent[i] >= 0 && shells.get(parent[i]).volume > 0))
                throw new IllegalArgumentException("Shell winding must alternate at cavity boundaries");
        var bodies = new ArrayList<ClosedSolid>();
        for (int i=0; i<shells.size(); i++) {
            if (shells.get(i).volume < 0) continue;
            var boundary = new ArrayList<>(shells.get(i).faces);
            for (int k=0; k<parent.length; k++) if (parent[k] == i) boundary.addAll(shells.get(k).faces);
            bodies.add(new ClosedSolid(boundary, density));
        }
        return List.copyOf(bodies);
    }
}
