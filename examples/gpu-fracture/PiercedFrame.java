package example;

import com.kltyton.lumenfx.api.client.fragment.ClosedSolid;
import com.kltyton.lumenfx.api.client.fragment.ConvexFracture;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Corner;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Face;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.GpuFragments;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments.Bond;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments.Fragment;
import com.kltyton.lumenfx.api.client.fragment.SolidFracture;
import com.kltyton.lumenfx.api.client.fragment.SolidRepair;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Runtime-built window frame. One surface with a through hole, no imported models or world edits. */
public final class PiercedFrame {
    private static final Point Z = new Point(0, 0, 1);
    public static final GpuFragments.Kick HIT = new GpuFragments.Kick(
            new Point(.15, 1.85, .45), 2.7f, new Point(.02, .65, 1.4), .35f);

    private static Point[] loop(double r, double z) {
        return new Point[]{new Point(-r,1.9-r,z), new Point(r,1.9-r,z),
                new Point(r,1.9+r,z), new Point(-r,1.9+r,z)};
    }

    private static Face quad(Point a, Point b, Point c, Point d) {
        return new Face(List.of(new Corner(a,0,0), new Corner(b,1,0),
                new Corner(c,1,1), new Corner(d,0,1)), 0, false);
    }

    public static ClosedSolid frame() {
        Point[] front = loop(1.55,.36), back = loop(1.55,-.36);
        Point[] innerFront = loop(.72,.36), innerBack = loop(.72,-.36);
        var faces = new ArrayList<Face>();
        for (int i = 0; i < 4; i++) {
            int j = (i+1)%4;
            faces.add(quad(front[i],front[j],innerFront[j],innerFront[i]));
            faces.add(quad(innerBack[i],innerBack[j],back[j],back[i]));
            faces.add(quad(back[i],back[j],front[j],front[i]));
            faces.add(quad(innerBack[i],innerFront[i],innerFront[j],innerBack[j]));
        }
        return ClosedSolid.of(faces, 1);
    }

    /** One body with a sealed void. The middle cut opens the cavity on both sides. */
    public static SolidFracture.Section hollowCase() {
        var shell = new ArrayList<Face>();
        for (boolean inner : new boolean[]{false, true}) {
            double r = inner ? .7 : 1, depth = inner ? .22 : .4;
            Point[] a = loop(r, inner ? -depth : depth), b = loop(r, inner ? depth : -depth);
            shell.add(quad(a[0],a[1],a[2],a[3]));
            shell.add(quad(b[3],b[2],b[1],b[0]));
            for (int i=0; i<4; i++) {
                int j = (i+1)%4;
                shell.add(quad(b[i],b[j],a[j],a[i]));
            }
        }
        return SolidFracture.section(ClosedSolid.of(shell, 1), Z, 0, 2);
    }

    /** Two annular caps, an anchored back plate, an intermediate layer and a breakable front. */
    public static CompletableFuture<PreparedFragments> layered(Executor workers) {
        return CompletableFuture.supplyAsync(() -> {
            var first = SolidFracture.section(frame(), Z, -.12, 2);
            var second = SolidFracture.section(first.positive().get(0), Z, .12, 2);
            return SolidFracture.prefractured(List.of(new Fragment(first.negative().get(0), true),
                    new Fragment(second.negative().get(0), false, 1),
                    new Fragment(second.positive().get(0), false, 2)))
                    .withBonds(List.of(new Bond(0,1,3.2f,1), new Bond(1,2,.6f,.9f)));
        }, workers);
    }

    /** A cut through two arms of a U returns two independent pieces on the negative side. */
    public static List<ClosedSolid> arms() {
        Point up = new Point(0,1,0);
        var upper = SolidFracture.section(frame(), up, 1.9, 2).positive().get(0);
        return SolidFracture.section(upper, up, 2.3, 2).negative();
    }

    /** Local alternative. The radius reaches both rails but leaves the opposite post pinned. */
    public static CompletableFuture<PreparedFragments> local(Executor workers) {
        var impact = new ConvexFracture.Impact(new Point(1.1,1.9,.1), 1.15, 7, 2, 130);
        return SolidFracture.cutAsync(frame(), impact, workers);
    }

    /** A slightly displaced corner, a flipped face and a missing 0.20-block square panel. */
    public static SolidRepair.Report repair() {
        Point[] a = loop(.1,.1), b = loop(.1,-.1);
        var damaged = new ArrayList<Face>();
        damaged.add(quad(a[3],a[2],a[1],a[0]));
        for (int i=0; i<4; i++) {
            int j = (i+1)%4;
            Point p = i == 0 ? a[i].add(new Point(.00002,0,0)) : a[i];
            damaged.add(quad(b[i],b[j],a[j],p));
        }
        return SolidRepair.repair(damaged, 1, new SolidRepair.Options(.00005,.29,4,1,2));
    }

    /** Prepare while the front layer is moving. Install on the render thread with instance.replace(cut). */
    public static CompletableFuture<SolidFracture.MovingCut> splitFront(PreparedFragments layers, Executor workers) {
        var impact = new ConvexFracture.Impact(new Point(1.1,1.9,.24), 1.15, 5, 2, 130);
        return SolidFracture.recutMovingAsync(layers, 2, impact, workers);
    }

    private PiercedFrame() {}
}
