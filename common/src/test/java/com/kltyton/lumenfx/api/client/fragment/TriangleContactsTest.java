package com.kltyton.lumenfx.api.client.fragment;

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

class TriangleContactsTest {
    private static Part block(int x, boolean fixed) {
        return new Part(ConvexSolid.box(new Point(x,0,0), new Point(x+1,1,1), 1, 0), fixed);
    }

    @Test void rangesFollowRenderedVerticesWithAndWithoutLinks() {
        var data = ConvexFracture.prefractured(List.of(block(-1,true), block(0,false), block(1,false)))
                .withBonds(List.of(new Bond(0,1,20,1))).withContactBudget(4);
        int start = 0;
        for (int body=0; body<3; body++) {
            assertEquals(12, data.triangleCount(body));
            int offset = (int)data.bodies.getFloat(80*body+64)*16;
            assertEquals(start, data.hulls.getFloat(offset+12));
            start += data.triangleCount(body);
            assertEquals(start, data.hulls.getFloat(offset+28));
            assertEquals(body, data.vertices.getFloat(start*144-48+12));
        }
        assertEquals(data.vertexCount(), 3*start);
        assertThrows(IndexOutOfBoundsException.class, () -> data.triangleCount(3));
    }

    @Test void budgetsIncludeBreakableLinksButSkipPairsOfFixedParts() {
        var data = ConvexFracture.prefractured(List.of(block(-1,true),block(0,false),block(1,true)))
                .withBonds(List.of(new Bond(0,1,20,1)));
        assertEquals(288, TriangleContacts.candidatePairs(data));
        assertDoesNotThrow(() -> new TriangleContacts(288).validate(data));
        assertThrows(IllegalArgumentException.class, () -> new TriangleContacts(287).validate(data));
        assertThrows(IllegalArgumentException.class, () -> new TriangleContacts(0));
        assertThrows(IllegalArgumentException.class, () -> new TriangleContacts(TriangleContacts.MAX_PAIRS+1));
    }

    @Test void rejectsDenseMeshesBeforeUploadEvenWhenThereAreNoPairs() {
        var bottom = new ArrayList<Corner>();
        var top = new ArrayList<Corner>();
        var faces = new ArrayList<Face>();
        int n = 132;
        for (int i=0; i<n; i++) {
            double angle = i*2*Math.PI/n;
            double x = Math.cos(angle), y = Math.sin(angle);
            bottom.add(new Corner(new Point(x,y,0),0,0));
            top.add(new Corner(new Point(x,y,1),0,0));
        }
        for (int i=0; i<n; i++) {
            int next = (i+1)%n;
            faces.add(new Face(List.of(bottom.get(i),bottom.get(next),top.get(next),top.get(i)),0,false));
        }
        Collections.reverse(bottom);
        faces.add(new Face(bottom,0,false));
        faces.add(new Face(top,0,false));
        var data = ConvexFracture.prefractured(List.of(new Part(new ConvexSolid(faces, 1), false)));
        assertEquals(524, data.triangleCount(0));
        assertEquals(0, TriangleContacts.candidatePairs(data));
        assertThrows(IllegalArgumentException.class, () -> TriangleContacts.DEFAULT.validate(data));
    }
}
