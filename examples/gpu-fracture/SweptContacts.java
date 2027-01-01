package example;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture;
import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Part;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.GpuFragments;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments.Bond;
import java.util.List;

/** Build on a worker, upload on the render thread. All dimensions are local block units. */
public record SweptContacts(PreparedFragments data, GpuFragments.Settings settings,
                            List<GpuFragments.Box> obstacles, GpuFragments.Kick impulse) {
    public static SweptContacts thinWall() {
        var center = new Point(-1, 1, 0);
        var cube = cube(center, .08, false);
        var wall = new GpuFragments.Box(new Point(0, 0, -1), new Point(.008, 2, 1));
        var launch = new GpuFragments.Kick(center, .08f, new Point(90 * cube.solid().mass(), 0, 0), 0);
        return new SweptContacts(ConvexFracture.prefractured(List.of(cube)),
                new GpuFragments.Settings(0, -10, .5f, 0, 0, 0, 10), List.of(wall), launch);
    }

    public static SweptContacts suspended() {
        var chain = ConvexFracture.prefractured(List.of(
                cube(new Point(0, 2, 0), .25, true),
                cube(new Point(0, 1.5, 0), .25, false),
                cube(new Point(0, 1, 0), .25, false)))
                .withBonds(List.of(new Bond(0, 1, 100, 1), new Bond(1, 2, 100, 1)));
        return new SweptContacts(chain, new GpuFragments.Settings(9.81f, 0, .05f, .5f, .1f, 0, 15),
                List.of(), new GpuFragments.Kick(new Point(0, 1, 0), .25f, new Point(.06, 0, 0), 0));
    }

    private static Part cube(Point center, double radius, boolean fixed) {
        var half = new Point(radius, radius, radius);
        return new Part(ConvexSolid.box(center.sub(half), center.add(half), 1, 0), fixed);
    }
}
