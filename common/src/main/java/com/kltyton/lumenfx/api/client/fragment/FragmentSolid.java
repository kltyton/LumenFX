package com.kltyton.lumenfx.api.client.fragment;

import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Inertia;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import java.util.List;

/** Rigid geometry. Closed solids use volume density. Open TriangleShell uses area density. */
public sealed interface FragmentSolid permits ConvexSolid, ClosedSolid, TriangleShell {
    List<Face> faces();
    List<Point> points();
    Point center();
    Inertia inertia();
    double volume();
    double density();
    default double mass() { return volume() * density(); }
}
