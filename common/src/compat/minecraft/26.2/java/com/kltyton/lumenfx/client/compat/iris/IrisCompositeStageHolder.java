package com.kltyton.lumenfx.client.compat.iris;

import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import com.kltyton.lumenfx.client.compat.shaderpack.SceneRadiance;
import org.jspecify.annotations.Nullable;

/** Exposes precomputed composite stage cutpoints on an Iris CompositeRenderer instance. */
public interface IrisCompositeStageHolder {
    IrisCompositeStagePlanner.StagePlan lumenfx$stagePlan(ColourEncoding initialEncoding);

    default IrisCompositeStagePlanner.StagePlan lumenfx$stagePlan(
            ColourEncoding initialEncoding,
            @Nullable String finalFragmentSource
    ) {
        return lumenfx$stagePlan(initialEncoding);
    }

    default @Nullable SceneRadiance lumenfx$sceneRadiance() { return null; }

    void lumenfx$setActiveFrameContext(Object frameBase);
}
