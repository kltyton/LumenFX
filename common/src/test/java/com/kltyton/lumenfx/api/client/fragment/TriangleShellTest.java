package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments.Fragment;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class TriangleShellTest {
    private static final Corner A = new Corner(new Point(-1,-1,0),0,0);
    private static final Corner B = new Corner(new Point(1,-1,0),1,0);
    private static final Corner C = new Corner(new Point(1,1,0),1,1);
    private static final Corner D = new Corner(new Point(-1,1,0),0,1);
    private static final Face TRI = new Face(List.of(A,B,C),0,false);

    @Test void integratesAreaAndInertiaIndependentlyOfWinding() {
        var plate = new TriangleShell(List.of(TRI,new Face(List.of(A,D,C),0,false)),3);
        assertEquals(Point.ZERO, plate.center());
        assertEquals(0, plate.volume());
        assertEquals(4, plate.area());
        assertEquals(12, plate.mass());
        assertEquals(4, plate.inertia().xx(), 1e-10);
        assertEquals(4, plate.inertia().yy(), 1e-10);
        assertEquals(8, plate.inertia().zz(), 1e-10);
        assertEquals(0, plate.inertia().xy(), 1e-10);
    }

    @Test void openSurfacesCanMoveButCannotBeCutAsVolumes() {
        var shell = new TriangleShell(List.of(TRI),1);
        var data = SolidFracture.prefractured(List.of(new Fragment(shell,false),new Fragment(shell,true)));
        new TriangleContacts(1).validate(data);
        assertEquals(1, TriangleContacts.candidatePairs(data));
        assertEquals(1, data.triangleCount(1));
        assertEquals(0, data.bodies.getFloat(76));
        assertEquals(-1, data.hulls.getFloat(44));
        var hit = new ConvexFracture.Impact(Point.ZERO, 2, 2, 0, 1);
        assertThrows(IllegalArgumentException.class, () -> SolidFracture.recutMovingAsync(data,0,hit,Runnable::run));
        assertThrows(IllegalArgumentException.class, () -> SolidFracture.recutAsync(data,0,hit,Runnable::run));
    }

    @Test void voxelCandidatesIncludeMovingShellsAndExcludeFixedOnes() {
        var plate = new TriangleShell(List.of(TRI, new Face(List.of(A, D, C), 0, false)), 1);
        var data = SolidFracture.prefractured(List.of(new Fragment(plate, false), new Fragment(plate, true)));
        assertEquals(0, TriangleContacts.candidateBoxPairs(data, 0));
        assertEquals(128, TriangleContacts.candidateBoxPairs(data, 64));
        assertThrows(IllegalArgumentException.class, () -> TriangleContacts.candidateBoxPairs(data, 65));
    }

    @Test void rejectsInvalidDensityAndDegenerateOrUntriangulatedFaces() {
        var bad = new Face(List.of(A,A,B),0,false);
        var quad = new Face(List.of(A,B,C,D),0,false);
        assertThrows(IllegalArgumentException.class, () -> new TriangleShell(List.of(TRI),Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> new TriangleShell(List.of(bad),1));
        assertThrows(IllegalArgumentException.class, () -> new TriangleShell(List.of(quad),1));
        assertThrows(IllegalArgumentException.class, () -> new TriangleShell(List.of(),1));
    }
}
