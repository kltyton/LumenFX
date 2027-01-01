package example;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture;
import com.kltyton.lumenfx.api.client.fragment.ConvexFracture.Part;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.GpuFragments;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments;
import com.kltyton.lumenfx.api.client.fragment.TriangleContacts;
import java.util.List;

/** A long moving bar catches the tip of a small fixed stop, clear of the bar's inscribed sphere. */
public final class TriangleImpact {
    private TriangleImpact() {}

    public static final GpuFragments.Settings SETTINGS = new GpuFragments.Settings(0, -3, .3f, 0, 0, 0, 15);
    public static final TriangleContacts CONTACTS = new TriangleContacts(144);

    /** Prepare on a worker. Use the same data for both contact modes. */
    public static PreparedFragments prepare() {
        var bar = ConvexSolid.box(new Point(-1.05, .95, -1), new Point(-.95, 1.05, 1), 1, 0);
        var stop = ConvexSolid.box(new Point(-.04, .94, .68), new Point(.04, 1.06, .8), 1, 1);
        var data = ConvexFracture.prefractured(List.of(new Part(bar,false),new Part(stop,true)));
        CONTACTS.validate(data);
        return data;
    }

    /** Send once on the first update, then advance with Kick.NONE. */
    public static GpuFragments.Kick launch(PreparedFragments data) {
        var bar = data.fragments().get(0).solid();
        return new GpuFragments.Kick(bar.center(), .25f, new Point(60*bar.mass(), 0, 0), 0);
    }
}
