package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.effect.render.mesh.StaticMeshGeometry;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Objects;
import org.joml.Matrix3d;

/**
 * Immutable closed convex geometry in emitter-local, Y-up blocks. Vertex winding is CCW
 * when seen from outside. Face corners keep independent UVs across seams.
 */
public final class ConvexSolid implements FragmentSolid {
    static final double EPS = 1e-8;
    private static final int MAX_FACES = 512;
    private static final int MAX_POINTS = 512;

    public record Point(double x, double y, double z) {
        public static final Point ZERO = new Point(0, 0, 0);
        public Point {
            if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z))
                throw new IllegalArgumentException("Non-finite fragment vector");
            // Negative zero must not split a welded edge.
            if (x == 0) x = 0;
            if (y == 0) y = 0;
            if (z == 0) z = 0;
        }
        public Point add(Point p) { return new Point(x + p.x, y + p.y, z + p.z); }
        public Point sub(Point p) { return new Point(x - p.x, y - p.y, z - p.z); }
        public Point mul(double s) { return new Point(x * s, y * s, z * s); }
        public Point cross(Point p) { return new Point(y*p.z - z*p.y, z*p.x - x*p.z, x*p.y - y*p.x); }
        public double dot(Point p) { return x*p.x + y*p.y + z*p.z; }
        public double length() { return Math.sqrt(dot(this)); }
        public Point unit() {
            double d = length();
            if (!(d > 1e-14 && Double.isFinite(d))) throw new IllegalArgumentException("Degenerate face or direction");
            return mul(1 / d);
        }
        double maxAbs() { return Math.max(Math.abs(x), Math.max(Math.abs(y), Math.abs(z))); }
    }

    public record Corner(Point position, double u, double v) {
        public Corner {
            if (position.maxAbs() > 512 || !(Math.abs(u) <= 65536 && Math.abs(v) <= 65536))
                throw new IllegalArgumentException("Expected local coordinates within 512 blocks and finite UVs");
        }
    }

    public record Face(List<Corner> corners, int material, boolean interior) {
        public Face {
            if (corners.size() < 3 || corners.size() > MAX_POINTS || material < 0 || material > 65535)
                throw new IllegalArgumentException("Invalid polygon size or material index");
            corners = List.copyOf(corners);
        }

        public Point normal() {
            Point n = Point.ZERO;
            Point a = corners.get(0).position;
            for (int i = 2; i < corners.size(); i++)
                n = n.add(corners.get(i - 1).position.sub(a).cross(corners.get(i).position.sub(a)));
            return n.unit();
        }
    }

    /** Inertia tensor about the volume centroid, in the solid's local basis. */
    public record Inertia(double xx, double yy, double zz, double xy, double xz, double yz) {
        Matrix3d matrix() { return new Matrix3d(xx, xy, xz, xy, yy, yz, xz, yz, zz); }
    }

    record Edge(Point a, Point b) {}
    private final List<Face> faces;
    private final List<Point> points;
    private final Point center;
    private final Inertia inertia;
    private final double volume, density, innerRadius;

    public ConvexSolid(List<Face> polygons, double density) {
        if (polygons.size() < 4 || polygons.size() > MAX_FACES || !(density >= .001 && density <= 1e6))
            throw new IllegalArgumentException("Convex source requires 4–512 faces and density in [0.001, 1e6]");
        faces = List.copyOf(polygons);
        this.density = density;
        var edges = new HashSet<Edge>();
        var unique = new LinkedHashSet<Point>();
        for (Face face : faces) {
            var corners = face.corners;
            var loop = new HashSet<Point>();
            for (int i = 0; i < corners.size(); i++) {
                Point a = corners.get(i).position, b = corners.get((i + 1) % corners.size()).position;
                if (!loop.add(a) || !edges.add(new Edge(a, b)) || a.sub(b).length() <= EPS)
                    throw new IllegalArgumentException("Duplicate vertex, zero edge or non-manifold edge");
                unique.add(a);
                if (unique.size() > MAX_POINTS || edges.size() > MAX_FACES * 6)
                    throw new IllegalArgumentException("Convex topology budget exceeded");
            }
        }
        if (unique.size() - edges.size() / 2 + faces.size() != 2)
            throw new IllegalArgumentException("Expected one closed convex shell");
        for (Edge e : edges) if (!edges.contains(new Edge(e.b, e.a)))
            throw new IllegalArgumentException("Open surface or inconsistent winding. Weld positions before export");
        points = List.copyOf(unique);
        var m = measure(points, faces, density, true);
        center = m.center();
        volume = m.volume();
        inertia = m.inertia();
        innerRadius = m.radius();
    }

    record Measures(Point center, double volume, Inertia inertia, double radius) {}

    // Signed tetrahedra remain valid when the integration origin is outside a concave shell.
    static Measures measure(List<Point> points, List<Face> faces, double density, boolean convex) {
        Point origin = average(points);
        double weight = 0;
        Point first = Point.ZERO;
        for (Face face : faces) {
            Point n = face.normal();
            var loop = face.corners;
            Point p = loop.get(0).position;
            if (convex) for (Point q : points) if (n.dot(q.sub(p)) > EPS)
                throw new IllegalArgumentException("Concave solid or inward face");
            for (int i = 0; i < loop.size(); i++) {
                Point a = loop.get(i).position, b = loop.get((i + 1) % loop.size()).position;
                if (Math.abs(n.dot(a.sub(p))) > EPS) throw new IllegalArgumentException("Non-planar polygon");
                Point inward = n.cross(b.sub(a)).unit();
                for (Corner c : loop) if (inward.dot(c.position.sub(a)) < -EPS)
                    throw new IllegalArgumentException("Concave or self-intersecting polygon");
            }
            Point a = p.sub(origin);
            for (int i = 2; i < loop.size(); i++) {
                Point b = loop.get(i - 1).position.sub(origin), c = loop.get(i).position.sub(origin);
                double v = a.dot(b.cross(c)) / 6;
                weight += v;
                first = first.add(a.add(b).add(c).mul(v * .25));
            }
        }
        if (!(weight > 1e-10)) throw new IllegalArgumentException("Fragment has negligible volume");
        Point center = origin.add(first.mul(1 / weight));
        // Second moment of each tetrahedron with one vertex at the final centroid.
        double[] m = new double[6];
        double radius = Double.POSITIVE_INFINITY;
        for (Face face : faces) {
            var loop = face.corners;
            Point a = loop.get(0).position.sub(center);
            radius = Math.min(radius, face.normal().dot(a));
            for (int i = 2; i < loop.size(); i++) {
                Point b = loop.get(i - 1).position.sub(center), c = loop.get(i).position.sub(center);
                double factor = density * a.dot(b.cross(c)) / 120;
                moment(m, a, factor);
                moment(m, b, factor);
                moment(m, c, factor);
                moment(m, a.add(b).add(c), factor);
            }
        }
        Inertia inertia = new Inertia(m[1]+m[2], m[0]+m[2], m[0]+m[1], -m[3], -m[4], -m[5]);
        if (!(inertia.xx > 0 && inertia.xx*inertia.yy > inertia.xy*inertia.xy
                && inertia.matrix().determinant() > 0 && (!convex || radius > EPS)))
            throw new IllegalArgumentException("Singular inertia or vanishing thickness");
        return new Measures(center, weight, inertia, radius);
    }

    static void moment(double[] m, Point v, double factor) {
        m[0] += v.x*v.x*factor;
        m[1] += v.y*v.y*factor;
        m[2] += v.z*v.z*factor;
        m[3] += v.x*v.y*factor;
        m[4] += v.x*v.z*factor;
        m[5] += v.y*v.z*factor;
    }

    static Point average(List<Point> points) {
        Point total = Point.ZERO;
        for (Point p : points) total = total.add(p);
        return total.mul(1.0 / points.size());
    }

    public List<Face> faces() { return faces; }
    public List<Point> points() { return points; }
    public Point center() { return center; }
    public Inertia inertia() { return inertia; }
    public double volume() { return volume; }
    public double density() { return density; }
    public double mass() { return volume * density; }
    public double innerRadius() { return innerRadius; }

    /** Import an already loaded, closed LFMesh. Material numbers follow section order. */
    public static ConvexSolid fromMesh(StaticMeshGeometry mesh, double blocksPerUnit, double density) {
        return new ConvexSolid(meshFaces(mesh, blocksPerUnit, MAX_FACES), density);
    }

    static List<Face> meshFaces(StaticMeshGeometry mesh, double blocksPerUnit, int limit) {
        Objects.requireNonNull(mesh);
        if (mesh.indexCount() > limit * 3 || !(blocksPerUnit > 0 && Double.isFinite(blocksPerUnit)))
            throw new IllegalArgumentException("Invalid LFMesh scale or triangle budget");
        List<Face> faces = new ArrayList<>();
        int slot = 0;
        for (var section : mesh.sections()) {
            for (int i = section.firstIndex(); i < section.firstIndex() + section.indexCount(); i += 3) {
                var corners = new ArrayList<Corner>(3);
                for (int j = 0; j < 3; j++) {
                    int v = mesh.index(i + j);
                    Point p = new Point(mesh.position(v, 0), mesh.position(v, 1), mesh.position(v, 2));
                    corners.add(new Corner(p.mul(blocksPerUnit),
                            mesh.textureCoordinateCount() == 0 ? 0 : mesh.textureCoordinate(0, v, 0),
                            mesh.textureCoordinateCount() == 0 ? 0 : mesh.textureCoordinate(0, v, 1)));
                }
                faces.add(new Face(corners, slot, false));
            }
            slot++;
        }
        return faces;
    }

    public static ConvexSolid box(Point min, Point max, double density, int material) {
        if (min.x >= max.x || min.y >= max.y || min.z >= max.z)
            throw new IllegalArgumentException("Empty or reversed box");
        Point[] p = new Point[8];
        for (int i = 0; i < 8; i++) p[i] = new Point((i & 1) == 0 ? min.x : max.x,
                (i & 2) == 0 ? min.y : max.y, (i & 4) == 0 ? min.z : max.z);
        List<Face> faces = new ArrayList<>();
        for (int[] ids : new int[][]{{0,4,6,2}, {1,3,7,5}, {0,1,5,4}, {2,6,7,3}, {0,2,3,1}, {4,5,7,6}}) {
            faces.add(new Face(List.of(new Corner(p[ids[0]], 0, 0), new Corner(p[ids[1]], 1, 0),
                    new Corner(p[ids[2]], 1, 1), new Corner(p[ids[3]], 0, 1)), material, false));
        }
        return new ConvexSolid(faces, density);
    }
}
