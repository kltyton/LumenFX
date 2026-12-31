package com.kltyton.lumenfx.client.compat.iris;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

import com.kltyton.lumenfx.client.compat.iris.IrisCompositeStagePlanner.PassInput;
import java.util.List;
import org.junit.jupiter.api.Test;

final class IrisSceneRadianceTest {
    private static final String OVERLAY = """
            float light = texelFetch(eyeAdaptation, ivec2(0, 0), 0).x;
            surface = GammaToLinear(texelFetch(baseTexture, coord, 0).rgb) * (light * 0.13);
            """;

    private static PassInput pass(String fragment) {
        return new PassInput("opaque", fragment, List.of(), false, false, 1);
    }

    @Test
    void usesThePackSamplerAndLinearOverlayFactor() {
        assertEquals(new IrisSceneRadiance("eyeAdaptation", 0.13f), IrisSceneRadiance.detect(List.of(pass(OVERLAY))));
        assertEquals(new IrisSceneRadiance("otherMeter", 0.25f), IrisSceneRadiance.detect(List.of(
                pass(OVERLAY.replace("eyeAdaptation", "otherMeter").replace("0.13", "0.25")))));
    }

    @Test
    void refusesUnrelatedOrAmbiguousAdaptationReads() {
        for (String source : List.of("/*" + OVERLAY + "*/", OVERLAY.replace(".x;", ".y;"),
                OVERLAY.replace("0.13", "0.0"), OVERLAY.replace("light *", "another *"),
                OVERLAY.replace("0, 0", "2, 0"), OVERLAY.replace("GammaToLinear", "tonemap"))) {
            assertNull(IrisSceneRadiance.detect(List.of(pass(source))));
        }
        assertNull(IrisSceneRadiance.detect(List.of(pass(OVERLAY), pass(OVERLAY.replace("0.13", "0.4")))));
    }
}
