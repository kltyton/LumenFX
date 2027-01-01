package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Impact;
import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Part;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class ConvexFractureTest {
    private static final ConvexSolid BOX = ConvexSolid.box(new Point(-1,-2,-3), new Point(1,2,3), 2, 4);
    private static final Impact HIT = new Impact(new Point(.75, .25, .5), .5, 9, 17, 42);

    @Test void exactMassAndInertia() {
        assertEquals(48, BOX.volume(), 1e-10);
        assertEquals(96, BOX.mass(), 1e-10);
        assertEquals(0, BOX.center().length(), 1e-10);
        assertEquals(416, BOX.inertia().xx(), 1e-9);
        assertEquals(320, BOX.inertia().yy(), 1e-9);
        assertEquals(160, BOX.inertia().zz(), 1e-9);
        assertEquals(0, BOX.inertia().xy(), 1e-9);
        assertEquals(1, BOX.innerRadius(), 1e-10);
    }

    @Test void localCutPreservesVolumeFirstMomentAndComplementaryCaps() {
        var mesh = ConvexFracture.cut(BOX, HIT);
        assertEquals(9, mesh.parts().stream().filter(p -> !p.fixed()).count());
        assertEquals(5, mesh.parts().stream().filter(Part::fixed).count());
        double mass = 0, active = 0;
        Point first = Point.ZERO, capBalance = Point.ZERO;
        for (Part p : mesh.parts()) {
            var solid = p.solid();
            mass += solid.mass();
            first = first.add(solid.center().mul(solid.mass()));
            if (!p.fixed()) {
                active += solid.volume();
                for (Point v : solid.points()) assertTrue(v.sub(HIT.point()).maxAbs() <= HIT.radius() + 1e-8);
            }
            assertTrue(solid.inertia().matrix().determinant() > 0);
            for (Face f : solid.faces()) {
                assertEquals(f.interior() ? 17 : 4, f.material());
                assertEquals(1, f.normal().length(), 1e-9);
                if (!f.interior()) continue;
                for (int i = 0; i < f.corners().size(); i++) {
                    var a = f.corners().get(i).position();
                    var b = f.corners().get((i + 1) % f.corners().size()).position();
                    capBalance = capBalance.add(a.cross(b));
                }
            }
        }
        assertEquals(BOX.mass(), mass, 1e-8);
        assertEquals(.75, active, 1e-8);
        assertEquals(0, first.length(), 1e-8);
        assertEquals(0, capBalance.length(), 1e-8);
        assertTrue(mesh.vertices.equals(ConvexFracture.cut(BOX, HIT).vertices));
    }

    @Test void facetedImpactBevelsTheBoundaryWithoutLosingVolume() {
        var hit = new Impact(Point.ZERO, .75, 8, 11, 482, ConvexFracture.Profile.FACETED);
        var mesh = ConvexFracture.cut(BOX, hit);
        assertTrue(mesh.parts().stream().filter(Part::fixed).count() > 6);
        assertEquals(8, mesh.parts().stream().filter(p -> !p.fixed()).count());
        double active = mesh.parts().stream().filter(p -> !p.fixed()).mapToDouble(p -> p.solid().volume()).sum();
        assertTrue(active > 0 && active < 1.5 * 1.5 * 1.5);
        assertEquals(48, mesh.parts().stream().mapToDouble(p -> p.solid().volume()).sum(), 1e-8);
        assertEquals(mesh.vertices, ConvexFracture.cut(BOX, hit).vertices);
    }

    @Test void asyncRecutAndPrefracturedInput() throws Exception {
        var workers = Executors.newFixedThreadPool(2);
        try {
            var first = ConvexFracture.cutAsync(BOX, HIT, workers).get(10, TimeUnit.SECONDS);
            var index = first.parts().size() - 1;
            var seed = first.parts().get(index);
            var hit = new Impact(seed.solid().center(), 8, 3, 8, 21);
            var next = ConvexFracture.recutAsync(first, index, hit, workers).get(10, TimeUnit.SECONDS);
            assertEquals(first.parts().size() + 2, next.parts().size());
            assertTrue(next.parts().get(index).level() > seed.level());
            assertEquals(BOX.mass(), next.parts().stream().mapToDouble(p -> p.solid().mass()).sum(), 1e-8);
            assertTrue(next.vertices.equals(ConvexFracture.prefractured(next.parts()).vertices));
        } finally { workers.shutdownNow(); }
    }

    @Test void sharedTriangleEdgesKeepWeldsAndUvSeams() {
        var faces = new ArrayList<Face>();
        for (Face f : BOX.faces()) {
            var c = f.corners();
            faces.add(new Face(c.subList(0, 3), 2, false));
            faces.add(new Face(List.of(c.get(0), c.get(2), c.get(3)), 3, false));
        }
        var solid = new ConvexSolid(faces, 2);
        for (int i = 0; i < 12; i++) {
            var cut = ConvexFracture.cut(solid, new Impact(new Point(0,0,3), 1.5, 12, 5, i));
            assertEquals(48, cut.parts().stream().mapToDouble(p -> p.solid().volume()).sum(), 1e-8);
            for (var part : cut.parts()) for (var face : part.solid().faces()) if (!face.interior())
                for (var v : face.corners()) assertTrue(v.u() >= 0 && v.u() <= 1 && v.v() >= 0 && v.v() <= 1);
        }
    }

    @Test void invalidAndOverBudgetInputsFailBeforeUpload() {
        assertThrows(IllegalArgumentException.class, () -> new ConvexSolid(BOX.faces().subList(1,6), 1));
        assertThrows(IllegalArgumentException.class, () -> new Point(Double.NaN,0,0));
        assertThrows(IllegalArgumentException.class, () -> new Impact(Point.ZERO, .1, 65, 0, 42));
        assertThrows(IllegalArgumentException.class, () -> ConvexFracture.cut(BOX, new Impact(Point.ZERO, .1, 64, 0, 42)));
        assertThrows(IllegalArgumentException.class, () -> ConvexFracture.cut(BOX,
                new Impact(new Point(5,5,5), .1, 3, 0, 24)));
        assertThrows(IllegalArgumentException.class, () ->
                ConvexFracture.prefractured(Collections.nCopies(65, new Part(BOX, true))));
    }
}
