package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Impact;
import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Part;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments.Bond;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.*;

class SolidRepairAndMotionTest {
    private static final SolidRepair.Options SMALL = new SolidRepair.Options(.0001,.36,4,1,7);
    private static final ConvexSolid CUBE = ConvexSolid.box(Point.ZERO, new Point(.25,.25,.25), 2, 3);

    private static Face reverse(Face f) {
        var c = new ArrayList<>(f.corners());
        Collections.reverse(c);
        return new Face(c, f.material(), f.interior());
    }

    @Test void weldedUvSeamReorientedAndPatchedOnlyWhenRequested() {
        var input = new ArrayList<>(CUBE.faces().subList(0,5));
        input.set(1,reverse(input.get(1)));
        var loop = new ArrayList<>(input.get(4).corners());
        Point original = loop.get(0).position();
        loop.set(0,new Corner(original.add(new Point(.00002,0,0)),.27,.91));
        input.set(4,new Face(loop,6,false));
        assertThrows(IllegalArgumentException.class, () -> ClosedSolid.components(input,2));
        var data = SolidRepair.repair(input,2,SMALL);
        assertEquals(1,data.weldedPositions());
        assertEquals(1,data.flippedFaces());
        assertEquals(1,data.filledHoles());
        var solid = data.solids().get(0);
        assertEquals(CUBE.mass(),solid.mass(),1e-12);
        assertTrue(solid.faces().stream().anyMatch(f -> f.material() == 7 && f.interior()));
        assertTrue(solid.faces().stream().filter(f -> f.material() == 6).flatMap(f -> f.corners().stream())
                .anyMatch(c -> c.position().equals(original) && c.u() == .27 && c.v() == .91));
        assertNotEquals(original, input.get(4).corners().get(0).position());
    }

    @Test void orientationFollowsNestingEvenIfAllSourceNormalsAreWrong() {
        var outer = ConvexSolid.box(new Point(-1,-1,-1),new Point(1,1,1),1,0);
        var shell = new ArrayList<>(outer.faces().stream().map(SolidRepairAndMotionTest::reverse).toList());
        shell.addAll(CUBE.faces());
        var report = SolidRepair.repair(shell,1,SMALL);
        assertEquals(12,report.flippedFaces());
        assertEquals(1,report.solids().size());
        assertEquals(8 - CUBE.volume(),report.solids().get(0).volume(),1e-10);
        var cut = SolidFracture.section(report.solids().get(0),new Point(0,0,1),.125,8);
        assertEquals(1,cut.positive().size());
        assertEquals(1,cut.negative().size());
        double area = 0;
        for (var f : cut.positive().get(0).faces()) if (f.interior()) {
            var c = f.corners();
            Point a = c.get(0).position();
            area += .5*c.get(1).position().sub(a).cross(c.get(2).position().sub(a)).length();
        }
        assertEquals(4 - .25*.25,area,1e-10);
    }

    @Test void rejectDestructiveWeldsOversizeOpeningsAndNonManifoldEdges() {
        var tiny = ConvexSolid.box(Point.ZERO,new Point(.00005,.5,.5),1,0);
        assertThrows(IllegalArgumentException.class, () -> SolidRepair.repair(tiny.faces(),1,SMALL));
        var open = CUBE.faces().subList(0,5);
        assertThrows(IllegalArgumentException.class, () -> SolidRepair.repair(open,1,
                new SolidRepair.Options(0,.2,4,1,0)));
        assertThrows(IllegalArgumentException.class, () -> SolidRepair.repair(open,1,
                new SolidRepair.Options(0,.36,4,0,0)));
        var duplicate = new ArrayList<>(CUBE.faces());
        duplicate.add(CUBE.faces().get(0));
        assertThrows(IllegalArgumentException.class, () -> SolidRepair.repair(duplicate,1,SMALL));
    }

    @Test void movingCutPreservesMaterialAndReindexesOnlySurvivingLinks() {
        var a = ConvexSolid.box(new Point(-2,-1,-1),new Point(-1,1,1),1,0);
        var b = ConvexSolid.box(new Point(-1,-1,-1),new Point(1,1,1),1,0);
        var c = ConvexSolid.box(new Point(1,-1,-1),new Point(2,1,1),1,0);
        var data = ConvexFracture.prefractured(List.of(new Part(a,true),new Part(b,false),new Part(c,false)))
                .withBonds(List.of(new Bond(0,1,.2f,1),new Bond(0,2,.8f,.5f)));
        var hit = new Impact(new Point(.9,.1,.1),.48,4,5,267);
        var cut = SolidFracture.recutMovingAsync(data,1,hit,Runnable::run).join();
        assertSame(data,cut.source());
        assertTrue(cut.childCount()>4);
        var result = cut.replacement();
        assertEquals(List.of(new Bond(0,cut.childCount()+1,.8f,.5f)),result.bonds());
        assertSame(c,result.fragments().get(result.fragments().size()-1).solid());
        Point velocity = new Point(.7,-.4,1.2), spin = new Point(.8,.3,-.51);
        Point momentum = Point.ZERO, angular = Point.ZERO;
        for (var part : result.fragments().subList(cut.index(),cut.index()+cut.childCount())) {
            assertFalse(part.fixed());
            var s = part.solid();
            Point arm = s.center().sub(b.center()), mv = velocity.add(spin.cross(arm)).mul(s.mass());
            momentum = momentum.add(mv);
            angular = angular.add(arm.cross(mv)).add(inertia(s,spin));
        }
        assertEquals(0,momentum.sub(velocity.mul(b.mass())).length(),1e-8);
        assertEquals(0,angular.sub(inertia(b,spin)).length(),1e-8);
        assertThrows(IllegalArgumentException.class, () -> SolidFracture.recutMovingAsync(data,0,hit,Runnable::run));
    }

    private static Point inertia(FragmentSolid s, Point w) {
        var i = s.inertia();
        return new Point(i.xx()*w.x()+i.xy()*w.y()+i.xz()*w.z(), i.xy()*w.x()+i.yy()*w.y()+i.yz()*w.z(),
                i.xz()*w.x()+i.yz()*w.y()+i.zz()*w.z());
    }

    @Test void invalidConstraintForestsAreRejected() {
        var data = ConvexFracture.prefractured(List.of(new Part(CUBE,false),new Part(CUBE,false),new Part(CUBE,true)));
        assertThrows(IllegalArgumentException.class, () -> data.withBonds(List.of(new Bond(0,1,1,1),new Bond(1,0,1,1))));
        assertThrows(IllegalArgumentException.class, () -> data.withBonds(List.of(new Bond(0,1,1,1),new Bond(2,1,1,1))));
        assertThrows(IllegalArgumentException.class, () -> data.withBonds(List.of(new Bond(1,2,1,1))));
    }
}
