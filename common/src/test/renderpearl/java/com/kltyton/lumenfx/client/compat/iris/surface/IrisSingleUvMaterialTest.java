package com.kltyton.lumenfx.client.compat.iris.surface;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class IrisSingleUvMaterialTest {
    private static final String SOURCE = """
            in vec2 coord;
            vec4 readNormal(vec2 t, float level) { return lfxSurf_texLodN(nrm, t, level); }
            vec4 readSpec(vec2 t, float level) { return lfxSurf_texLodS(spec, t, level); }
            void main() {
                float m = 0.5;
                vec4 base = lfxSurf_texLodA(colorMap, coord, m);
                if (base.a < 0.004) discard;
                vec3 n = decode(readNormal(coord, m).rgb);
                vec4 s = readSpec(coord, 0.0f);
            }
            """;

    @Test
    void sameUvRetainsAllSamplesTheirLodsAndLowCoverageBehavior() {
        String result = IrisSingleUvMaterial.apply(SOURCE);
        assertTrue(result.contains("textureLod(colorMap, coord, m)"));
        assertTrue(result.contains("textureLod(nrm, coord, m)"));
        assertTrue(result.contains("textureLod(spec, coord, 0.0f)"));
        assertTrue(result.contains("base.a >= 0.01"));
        assertTrue(result.contains("covered ? 1 : 2"));
        assertTrue(result.contains("if (base.a < 0.004) discard;"));
        assertTrue(result.contains("decode(lfxSurf_sharedNormal.rgb)"));
        assertTrue(result.contains("vec4 s = lfxSurf_sharedSpec;"));
        assertEquals(result.indexOf("lfxSurf_evaluate("), result.lastIndexOf("lfxSurf_evaluate("));
        assertSame(result, IrisSingleUvMaterial.apply(result));
    }

    @Test
    void distinctUvsLodsModifiedHelpersAndBranchesRemainIndependent() {
        for (String source : new String[]{
                SOURCE.replace("readNormal(coord, m)", "readNormal(shifted, m)"),
                SOURCE.replace("readNormal(coord, m)", "readNormal(coord, m * 2.0)"),
                SOURCE.replace("spec, t, level", "spec, t * 2.0, level"),
                SOURCE.replace("discard;", "discard; m += 1.0;"),
                SOURCE.replace("in vec2", "uniform vec2"),
                SOURCE.replace("vec4 base", "if (visible) { vec4 base") + "}"
        }) assertSame(source, IrisSingleUvMaterial.apply(source));
    }
}
