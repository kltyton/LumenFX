package com.kltyton.lumenfx.client.render.shader;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;

import org.junit.jupiter.api.Test;

final class LumenLegacyFragmentShadersTest {
    @Test
    void roundsOnlyTheInterpolatedBitMaskAndOnlyOnce() {
        String shader = """
                #version 330
                in float effectDynamicValid;
                out vec4 result;
                void main() {
                    int channels = (int(effectDynamicValid) & 1) | (int(effectDynamicValid) & 4);
                    int other = int(result.r) & 1;
                    int ordinary = int(effectDynamicValid);
                    uint full = uint(effectDynamicValid) & 2u;
                    result = vec4(channels);
                }
                """;
        String expected = shader.replace("(int(effectDynamicValid) &", "(int(round(effectDynamicValid)) &");
        String patched = LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, shader);
        assertEquals(expected, patched);
        assertEquals(expected, LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, patched));
        String layout = "layout(location = 4) ";
        assertEquals(expected.replace("in float", layout + "in float"),
                LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, shader.replace("in float", layout + "in float")));
    }

    @Test
    void leavesIntegerMasksAndUnrelatedDeclarationsAlone() {
        for (String declaration : new String[]{"flat in int", "flat in uint", "uniform float"}) {
            String shader = "#version 330\n// in float effectDynamicValid;\n" + declaration
                    + " effectDynamicValid;\nvoid main() { int a = int(effectDynamicValid) & 1; }\n";
            assertSame(shader, LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, shader));
        }
    }
}
