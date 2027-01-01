package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Part;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.Arrays;
import java.util.List;
import java.util.Objects;

/** Immutable CPU upload snapshot. Reuse on any number of independent GPU instances. */
public final class PreparedFragments {
    /** General view used by both the convex fast path and the closed-shell cutter. */
    public record Fragment(FragmentSolid solid, boolean fixed, int level) {
        public Fragment {
            Objects.requireNonNull(solid);
            if (level < 0 || level > 64) throw new IllegalArgumentException("Fragment depth exceeds 64");
        }
        public Fragment(FragmentSolid solid, boolean fixed) { this(solid, fixed, 0); }
    }

    /** Rest-pose attachment. Impulses are in mass * blocks/s. Stiffness is the per-step response in (0,1]. */
    public record Bond(int parent, int child, float breakImpulse, float stiffness) {
        public Bond {
            if (parent < 0 || child < 0 || parent == child || !(breakImpulse > 0 && breakImpulse <= 1e7f)
                    || !(stiffness > 0 && stiffness <= 1))
                throw new IllegalArgumentException("Invalid fragment attachment");
        }
    }

    private static final int BODY_BYTES = 80;
    private final List<Part> parts;
    private final List<Fragment> fragments;
    private final List<Bond> bonds;
    private final int contactBudget;
    final ByteBuffer bodies, hulls, vertices, state;

    PreparedFragments(List<Part> parts) {
        this(convexFragments(parts), 1);
    }

    private static List<Fragment> convexFragments(List<Part> parts) {
        if (parts.size() > ConvexFracture.MAX_BODIES) throw new IllegalArgumentException("Too many convex fragments");
        return parts.stream().map(p -> new Fragment(p.solid(), p.fixed(), p.level())).toList();
    }

    static PreparedFragments of(List<Fragment> fragments) {
        return new PreparedFragments(fragments, 8);
    }

    static PreparedFragments of(List<Fragment> fragments, int contactBudget) {
        return new PreparedFragments(fragments, contactBudget);
    }

    private PreparedFragments(List<Fragment> input, int contactBudget) {
        if (input.isEmpty() || input.size() > ConvexFracture.MAX_BODIES || contactBudget < 1 || contactBudget > 16)
            throw new IllegalArgumentException("Expected 1–64 fragments and 1–16 contacts per body");
        this.fragments = List.copyOf(input);
        this.parts = fragments.stream().allMatch(f -> f.solid instanceof ConvexSolid)
                ? fragments.stream().map(f -> new Part((ConvexSolid) f.solid, f.fixed, f.level)).toList() : List.of();
        this.bonds = List.of();
        this.contactBudget = contactBudget;
        int triangles = 0, points = 0;
        for (var part : fragments) {
            points += part.solid().points().size();
            for (var face : part.solid().faces()) triangles += face.corners().size() - 2;
        }
        if (triangles > ConvexFracture.MAX_TRIANGLES)
            throw new IllegalArgumentException("Fragment triangle budget exceeded");
        bodies = buffer(fragments.size() * BODY_BYTES);
        state = buffer(fragments.size() * 64);
        hulls = buffer((points + fragments.size() * contactBudget) * 16);
        vertices = buffer(triangles * 3 * 48);
        for (int id = 0; id < fragments.size(); id++) {
            Fragment part = fragments.get(id);
            FragmentSolid solid = part.solid();
            Point center = solid.center();
            var inverse = solid.inertia().matrix().invert();
            vec(bodies, center, part.fixed() ? 0 : 1 / solid.mass());
            vec(bodies, new Point(inverse.m00(), inverse.m01(), inverse.m02()), 0);
            vec(bodies, new Point(inverse.m10(), inverse.m11(), inverse.m12()), 0);
            vec(bodies, new Point(inverse.m20(), inverse.m21(), inverse.m22()), 0);
            int start = hulls.position() / 16;
            double bound = 0;
            for (Point p : solid.points()) {
                Point local = p.sub(center);
                bound = Math.max(bound, local.length());
                vec(hulls, local, 0);
            }
            List<ContactCover.Ball> cover = solid instanceof TriangleShell
                    ? List.of() : ContactCover.build(solid, contactBudget, bound);
            for (var ball : cover) vec(hulls, ball.center().sub(center), ball.radius());
            bodies.putFloat(start).putFloat(solid.points().size()).putFloat((float) bound).putFloat(cover.size());
            vec(state, center, -1);
            vec(state, Point.ZERO, 1);
            vec(state, Point.ZERO, 0);
            vec(state, Point.ZERO, 0);
            int firstTriangle = vertices.position() / 144;
            for (var face : solid.faces()) {
                Point normal = face.normal();
                var loop = face.corners();
                Corner first = loop.get(0);
                for (int j = 2; j < loop.size(); j++) {
                    Corner b = loop.get(j - 1), c = loop.get(j);
                    if (b.position().sub(first.position()).cross(c.position().sub(first.position())).length() < 1e-14)
                        continue;
                    for (int k = 0; k < 3; k++) {
                        Corner corner = k == 0 ? first : k == 1 ? b : c;
                        vec(vertices, corner.position().sub(center), id);
                        vec(vertices, normal, face.material());
                        vertices.putFloat((float) corner.u()).putFloat((float) corner.v())
                                .putFloat(face.interior() ? 1 : 0).putFloat(0);
                    }
                }
            }
            // The first three support points' unused W lanes index the emitted triangles
            // (after skipping degenerate fan corners) and tag the surface type.
            hulls.putFloat(start * 16 + 12, firstTriangle);
            hulls.putFloat(start * 16 + 28, vertices.position() / 144);
            hulls.putFloat(start * 16 + 44, solid instanceof ConvexSolid ? 1 : solid instanceof TriangleShell ? -1 : 0);
        }
        bodies.flip();
        state.flip();
        hulls.flip();
        vertices.flip();
    }

    private PreparedFragments(PreparedFragments source, List<Bond> input) {
        fragments = source.fragments;
        parts = source.parts;
        state = source.state;
        hulls = source.hulls;
        vertices = source.vertices;
        contactBudget = source.contactBudget;
        if (input.size() >= fragments.size()) throw new IllegalArgumentException("Too many parent links");
        bonds = List.copyOf(input);
        int[] parent = new int[fragments.size()];
        Arrays.fill(parent, -1);
        for (var b : bonds) {
            if (b.child >= parent.length || b.parent >= parent.length || parent[b.child] >= 0
                    || fragments.get(b.child).fixed)
                throw new IllegalArgumentException("Each movable child may have only one valid parent");
            for (int p = b.parent; p >= 0; p = parent[p])
                if (p == b.child) throw new IllegalArgumentException("Cycle in fragment attachment tree");
            parent[b.child] = b.parent;
        }
        bodies = buffer(source.bodies.remaining());
        bodies.put(source.bodies.duplicate()).flip();
        // Spare w components in the inverse inertia columns. Zero means no parent.
        for (var old : source.bonds) writeBond(old.child, 0, 0, 0);
        for (var b : bonds) writeBond(b.child, b.parent + 1, b.breakImpulse, b.stiffness);
    }

    private void writeBond(int child, int parent, float limit, float stiffness) {
        int base = child * BODY_BYTES;
        bodies.putFloat(base + 28, parent).putFloat(base + 44, limit).putFloat(base + 60, stiffness);
    }

    /** Replace the attachment forest. The mesh and contact upload data remain shared. */
    public PreparedFragments withBonds(List<Bond> attachments) {
        return new PreparedFragments(this, attachments);
    }

    /** Rebuild the interior sphere approximation on a worker. Budget is 1–16 spheres per body. */
    public PreparedFragments withContactBudget(int count) {
        if (count == contactBudget) return this;
        var next = new PreparedFragments(fragments, count);
        return bonds.isEmpty() ? next : next.withBonds(bonds);
    }

    private static ByteBuffer buffer(int bytes) {
        return ByteBuffer.allocateDirect(bytes).order(ByteOrder.LITTLE_ENDIAN);
    }

    static void vec(ByteBuffer buffer, Point p, double w) {
        if (p.maxAbs() > 1e28 || !(Math.abs(w) <= 1e28))
            throw new IllegalArgumentException("Fragment exceeds GPU numeric range");
        buffer.putFloat((float) p.x()).putFloat((float) p.y()).putFloat((float) p.z()).putFloat((float) w);
    }

    /** Original strongly typed convex view. For general shells use fragments(). */
    public List<Part> parts() {
        if (parts.isEmpty()) throw new IllegalStateException("Use fragments() for non-convex input");
        return parts;
    }
    public List<Fragment> fragments() { return fragments; }
    public List<Bond> bonds() { return bonds; }
    public int contactBudget() { return contactBudget; }
    public int triangleCount(int body) {
        Objects.checkIndex(body, fragments.size());
        int index = (int) bodies.getFloat(body * BODY_BYTES + 64) * 16;
        return (int) (hulls.getFloat(index + 28) - hulls.getFloat(index + 12));
    }
    public int vertexCount() { return vertices.remaining() / 48; }
    /** Includes both states, the bind mesh, the drawable output and per-instance controls. */
    public long deviceBytes() {
        return bodies.remaining() + hulls.remaining() + 2L * (state.remaining() + vertices.remaining()) + 64;
    }
}
