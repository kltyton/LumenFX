package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import java.util.ArrayList;
import java.util.List;

/** Bounded interior sphere cover for the GPU contact pass. Computed once on the topology worker. */
final class ContactCover {
    record Ball(Point center, double radius) {}

    private record Boundary(Point a, Point edge, Point inward) {
        double distanceSquared(Point p) {
            Point delta = p.sub(a);
            double t = Math.max(0, Math.min(1, edge.dot(delta) / edge.dot(edge)));
            Point residual = delta.sub(edge.mul(t));
            return residual.dot(residual);
        }
    }

    private static final class Panel {
        final Point normal;
        final Point inside;
        final Boundary[] edges;
        final double area;
        boolean used;

        Panel(Face face) {
            normal = face.normal();
            var loop = face.corners();
            edges = new Boundary[loop.size()];
            Point first = loop.get(0).position(), sum = Point.ZERO;
            double total = 0;
            for (int i = 0; i < loop.size(); i++) {
                Point a = loop.get(i).position(), b = loop.get((i + 1) % loop.size()).position();
                Point edge = b.sub(a);
                edges[i] = new Boundary(a, edge, normal.cross(edge));
                double weight = a.sub(first).cross(b.sub(first)).length();
                total += weight;
                sum = sum.add(first.add(a).add(b).mul(weight));
            }
            inside = sum.mul(1 / (3 * total));
            area = total * .5;
        }

        boolean intersects(Point center, double squared) {
            double height = normal.dot(center.sub(edges[0].a));
            if (height * height >= squared) return false;
            boolean inFace = true;
            for (Boundary edge : edges) {
                if (edge.inward.dot(center.sub(edge.a)) < 0) {
                    inFace = false;
                    break;
                }
            }
            if (inFace) return true;
            for (Boundary edge : edges) if (edge.distanceSquared(center) < squared) return true;
            return false;
        }

        Ball tangentBall(List<Panel> panels, double diameter) {
            // Expanding from a face along its inward normal gives nested balls. The first
            // intersection with any other patch bounds the radius, also at a re-entrant edge.
            double lo = 0, hi = diameter;
            for (int it = 0; it < 28; it++) {
                double r = (lo + hi) * .5;
                Point c = inside.sub(normal.mul(r));
                boolean blocked = false;
                for (var panel : panels) if (panel != this && panel.intersects(c, r*r*(1 - 1e-10))) {
                    blocked = true;
                    break;
                }
                if (blocked) hi = r;
                else lo = r;
            }
            return new Ball(inside.sub(normal.mul(lo)), lo * .99999);
        }
    }

    static List<Ball> build(FragmentSolid solid, int budget, double outerRadius) {
        var balls = new ArrayList<Ball>(budget);
        if (solid instanceof ConvexSolid convex) {
            balls.add(new Ball(convex.center(), convex.innerRadius()));
            if (budget == 1) return balls;
        }
        var panels = solid.faces().stream().map(Panel::new).toList();
        // Prefer distributed patches, not the first N faces in exporter order. Bound wasted
        // searches on nearly planar or highly tessellated surfaces.
        for (int i = 0; balls.size() < budget && i < budget * 2; i++) {
            Panel best = null;
            double score = -1;
            for (var panel : panels) {
                if (panel.used) continue;
                double gap = 2 * outerRadius;
                for (var b : balls) gap = Math.min(gap, panel.inside.sub(b.center).length() - b.radius);
                double weight = Math.max(0, gap) * Math.sqrt(panel.area);
                if (weight > score) {
                    best = panel;
                    score = weight;
                }
            }
            if (best == null || score <= 0) break;
            best.used = true;
            Ball candidate = best.tangentBall(panels, 2 * outerRadius);
            if (candidate.radius <= ConvexSolid.EPS) continue;
            boolean covered = false;
            for (Ball b : balls) if (candidate.center.sub(b.center).length() + candidate.radius <= b.radius * 1.001) {
                covered = true;
                break;
            }
            if (!covered) balls.add(candidate);
        }
        if (balls.isEmpty()) throw new IllegalArgumentException("No stable interior contact proxy. Check mesh scale");
        return balls;
    }

    private ContactCover() {}
}
