package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Inertia;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * A rigid, zero-thickness set of two-sided collision triangles. Each triangle contributes its
 * area, including overlapping or repeated faces. Density is mass per square block. No interior
 * is inferred. Use TriangleContacts for installation, including scenes with voxel boxes.
 */
public final class TriangleShell implements FragmentSolid {
    private final List<Face> faces;
    private final List<Point> points;
    private final double area, density;
    private final Point center;
    private final Inertia inertia;

    public TriangleShell(List<Face> triangles, double surfaceDensity) {
        if (triangles.isEmpty() || triangles.size() > TriangleContacts.MAX_TRIANGLES_PER_BODY
                || !(surfaceDensity >= .001 && surfaceDensity <= 1e6))
            throw new IllegalArgumentException("Expected 1–512 surface triangles and mass/area in [0.001, 1e6]");
        faces = List.copyOf(triangles);
        density = surfaceDensity;
        var unique = new LinkedHashSet<Point>();
        Point weighted = Point.ZERO;
        double total = 0;
        for (var face : faces) {
            if (face.corners().size() != 3) throw new IllegalArgumentException("Triangulate shell faces before import");
            Point a = face.corners().get(0).position(), b = face.corners().get(1).position();
            Point c = face.corners().get(2).position();
            double weight = b.sub(a).cross(c.sub(a)).length() * .5;
            if (!(weight > 1e-10)) throw new IllegalArgumentException("Degenerate shell triangle");
            total += weight;
            weighted = weighted.add(a.add(b).add(c).mul(weight/3));
            unique.add(a);
            unique.add(b);
            unique.add(c);
        }
        points = List.copyOf(unique);
        center = weighted.mul(1.0/total);
        area = total;
        double[] m = new double[6];
        for (var face : faces) {
            Point a = face.corners().get(0).position().sub(center);
            Point b = face.corners().get(1).position().sub(center);
            Point c = face.corners().get(2).position().sub(center);
            // Integral of xx^T over a uniform triangular lamina, relative to the mass center.
            double factor = density * b.sub(a).cross(c.sub(a)).length() / 24;
            ConvexSolid.moment(m,a,factor);
            ConvexSolid.moment(m,b,factor);
            ConvexSolid.moment(m,c,factor);
            ConvexSolid.moment(m,a.add(b).add(c),factor);
        }
        inertia = new Inertia(m[1]+m[2], m[0]+m[2], m[0]+m[1], -m[3], -m[4], -m[5]);
        if (!(inertia.xx() > 0 && inertia.xx()*inertia.yy() > inertia.xy()*inertia.xy()
                && inertia.matrix().determinant() > 0))
            throw new IllegalArgumentException("Singular shell inertia");
    }

    public static TriangleShell fromMesh(StaticMeshGeometry mesh, double blocksPerUnit, double surfaceDensity) {
        return new TriangleShell(ConvexSolid.meshFaces(mesh, blocksPerUnit, TriangleContacts.MAX_TRIANGLES_PER_BODY),
                surfaceDensity);
    }

    public List<Face> faces() { return faces; }
    public List<Point> points() { return points; }
    public Point center() { return center; }
    public Inertia inertia() { return inertia; }
    public double volume() { return 0; }
    public double area() { return area; }
    public double density() { return density; }
    @Override public double mass() { return area * density; }
}
