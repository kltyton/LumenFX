package example;

import com.kltyton.lumenfx.api.client.fragment.ConvexFracture;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid;
import com.kltyton.lumenfx.api.client.fragment.ConvexSolid.Point;
import com.kltyton.lumenfx.api.client.fragment.GpuFragments;
import com.kltyton.lumenfx.api.client.fragment.PreparedFragments;
import com.kltyton.lumenfx.gpu.pipeline.LumenCompareOp;
import com.kltyton.lumenfx.gpu.pipeline.LumenDepthStencilState;
import com.kltyton.lumenfx.gpu.pipeline.LumenRenderPipeline;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Host example with an orthographic preview shader. Keep one session for many panels. */
public final class CeramicPanel {
    private static final Point HIT = new Point(.35, 2.45, .29);
    public static final GpuFragments.Kick IMPULSE =
            new GpuFragments.Kick(HIT, 2.8f, new Point(.03,.06,.26), .62f);
    public static final LumenRenderPipeline PIPELINE = LumenRenderPipeline.builder()
            .withLocation("fractured:preview")
            .withVertexShader("fractured:core/preview")
            .withFragmentShader("fractured:core/preview")
            .withVertexBinding(0, GpuFragments.FORMAT)
            // DirectGL converts the host's reversed-Z compare to GL_LEQUAL for this conventional preview.
            .withDepthStencilState(new LumenDepthStencilState(LumenCompareOp.GREATER_THAN_OR_EQUAL, true))
            .withCull(true).build();

    public static CompletableFuture<PreparedFragments> prepare(Executor workers) {
        var source = ConvexSolid.box(new Point(-2, .45, -.3), new Point(2, 3.85, .3), 1, 0);
        return ConvexFracture.cutAsync(source, new ConvexFracture.Impact(HIT, 1.12, 22, 2, 482,
                ConvexFracture.Profile.FACETED), workers);
    }

    public static GpuFragments.Instance install(GpuFragments gpu, PreparedFragments panel) {
        var physics = new GpuFragments.Settings(9.81f, 0, .28f, .62f, .27f, .01f, 12);
        return gpu.upload(panel, physics, List.of());
    }

    private CeramicPanel() {}
}
