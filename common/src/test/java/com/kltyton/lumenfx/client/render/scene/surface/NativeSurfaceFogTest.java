package com.kltyton.lumenfx.client.render.scene.surface;

import com.kltyton.lumenfx.client.resource.shader.glsl.GlslSourceException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class NativeSurfaceFogTest {
    private static final String BODY = """
            vec4 color = pixel;
            color *= v_Color;
            #ifdef ALPHA_CUTOUT
            if (color.a < ALPHA_CUTOUT) { discard; }
            #endif
            fragColor = _linearFog(color, v_FragDistance, u_FogColor, u_EnvironmentFog, u_RenderFog, %s);
            """;
    private static final String FOG = """
            float fogValue = max(1.0 - fadeFactor, total_fog_value(fragDistance.y, fragDistance.x, environmentFog.x, environmentFog.y, renderFog.x, renderFog.y));
            return vec4(mix(fragColor.rgb, fogColor.rgb, fogValue * fogColor.a), fragColor.a);
            """;
    private static final String FUNCTIONS = """
            vec4 _linearFog(vec4 fragColor) {
                %s
            }
            float total_fog_value(float d) {
                return max(linear_fog_value(sphericalVertexDistance, environmentalStart, environmantalEnd),
                    linear_fog_value(cylindricalVertexDistance, renderDistanceStart, renderDistanceEnd));
            }
            float linear_fog_value(float d) {
                if (vertexDistance <= fogStart) { return 0.0; } else if (vertexDistance >= fogEnd) { return 1.0; }
                return (vertexDistance - fogStart) / (fogEnd - fogStart);
            }
            """;

    @Test
    void sodiumVertexFadeAndLegacyGuardAreTwoExactContracts() {
        String current = FUNCTIONS.formatted(FOG);
        String legacy = FUNCTIONS.formatted("#ifdef USE_FOG\n" + FOG + "#else\nreturn fragColor;\n#endif\n");
        for (String name : new String[]{"v_fadeFactor", "fadeFactor"}) {
            boolean vertex = name.startsWith("v_");
            String body = BODY.formatted(name);
            assertEquals(name, NativeSurfaceResponseContract.sodiumFadeArgument(body));
            String matched = vertex ? current : legacy;
            NativeSurfaceResponseContract.requireSodium(matched, body, "pixel", name);
            assertThrows(GlslSourceException.class, () -> NativeSurfaceResponseContract.requireSodium(
                    vertex ? legacy : current, body, "pixel", name));
            assertThrows(GlslSourceException.class, () -> NativeSurfaceResponseContract.requireSodium(
                    matched.replace("1.0 - fadeFactor", "1.0 + fadeFactor"), body, "pixel", name));
        }
        assertThrows(GlslSourceException.class,
                () -> NativeSurfaceResponseContract.sodiumFadeArgument(BODY.formatted("other")));
    }
}
