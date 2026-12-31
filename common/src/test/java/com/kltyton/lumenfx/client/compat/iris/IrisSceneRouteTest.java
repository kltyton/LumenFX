package com.kltyton.lumenfx.client.compat.iris;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.kltyton.lumenfx.client.compat.iris.IrisCompositeStagePlanner.PassInput;
import com.kltyton.lumenfx.client.compat.iris.IrisCompositeStagePlanner.StagePlan;
import com.kltyton.lumenfx.client.compat.shaderpack.ColourEncoding;
import java.util.List;
import org.junit.jupiter.api.Test;

final class IrisSceneRouteTest {
    private static PassInput pass(String body, int alt, int... outputs) {
        int writes = 0;
        int slot = -1;
        for (int i = 0; i < outputs.length; ++i) {
            writes |= 1 << outputs[i];
            if (outputs[i] == 0) slot = i;
        }
        return new PassInput("composition", "void main() { " + body + " }", List.of(),
                slot >= 0, (alt & 1) != 0, writes, slot, alt, outputs);
    }

    private static StagePlan plan(PassInput... passes) {
        return IrisCompositeStagePlanner.plan(List.of(passes), 0, ColourEncoding.LINEAR, null);
    }

    private static PassInput lighting(String sky) {
        return pass("""
                float depth = uintBitsToFloat(texelFetch(depthtexS, pixel, 0).x);
                if (depth < 1.0) {
                    vec3 albedo = texelFetch(colortex0, pixel, 0).rgb;
                    vec3 worldNormal = texture(colortex1, uv).xyz;
                    vec3 color = HeldLighting(albedo, worldNormal);
                    imageStore(colorimg9, pixel, vec4(color, 0.0));
                    framebuffer_mainOutput = vec4(max(color * albedo, vec3(0.0)), 0.0);
                } %s
                """.formatted(sky == null ? "" : "else { " + sky + " }"), 0, 6);
    }

    @Test
    void waitsForLitSolidsInDimensionsWithoutSky() {
        var fog = pass("fragColor = texture(colortex6, uv) * texture(colortex3, uv).a;", 64, 6);
        var present = pass("result = texture(colortex6, uv);", 0, 0);
        for (var lighting : List.of(lighting(""), lighting(null))) {
            var route = plan(lighting, fog, present);
            assertEquals(1, route.sceneReadyPassIndex());
            assertEquals(6, route.initialColorAttachment());
            assertTrue(route.sceneReadyAltSide());
            assertFalse(route.canSplitOpaque());
        }
    }

    @Test
    void fallbackUsesItsOwnFlipAtEachCutIncludingTheEnd() {
        for (int flipped : new int[]{0, 1, 64, 65}) {
            var fog = pass("fragColor = texture(colortex6, uv);", flipped, 6);
            var dof = pass("fragColor = DoDOF(texture(colortex6, uv));", 0, 6);
            var motion = pass("fragColor = DoMotionBlur(texture(colortex6, uv));", flipped ^ 65, 6);
            var route = IrisCompositeStagePlanner.plan(
                    List.of(lighting(null), fog, dof, motion), flipped, ColourEncoding.LINEAR,
                    "void main(){ outColor = texture(colortex6, uv); }");
            assertEquals(1, route.sceneReadyPassIndex());
            assertEquals(3, route.afterDofPassIndex());
            assertEquals(4, route.afterMotionBlurPassIndex());
            assertEquals(6, route.initialColorAttachment());
            for (int attachment : new int[]{0, 6}) {
                boolean alt = (flipped & (1 << attachment)) != 0;
                assertEquals(alt, route.sceneReadyAltSide(attachment));
                assertEquals(!alt, route.afterDofAltSide(attachment));
                assertEquals(alt, route.afterMotionBlurAltSide(attachment));
            }
            assertFalse(route.afterDofAltSide(-1));
            assertFalse(route.sceneReadyAltSide(32));
        }
    }

    @Test
    void onlySplitsOpaqueForAnAlreadyLivePrimaryScene() {
        assertTrue(plan(pass("result = texture(colortex0, uv);", 1, 0)).canSplitOpaque());
        var secondary = plan(pass("result = texture(colortex4, uv);", 16, 0));
        assertEquals(0, secondary.sceneReadyPassIndex());
        assertEquals(4, secondary.initialColorAttachment());
        assertFalse(secondary.canSplitOpaque());
        var resolveToPrimary = pass("""
                float depth = texture(depthtex0, uv).r;
                if (depth < 1.0) {
                    vec3 albedo = texture(colortex1, uv).rgb;
                    vec3 normal = texture(colortex2, uv).xyz;
                    fragColor = vec4(lighting(albedo, normal), 1);
                }
                """, 0, 0);
        var primary = plan(resolveToPrimary, pass("fragColor = texture(colortex0, uv);", 1, 0));
        assertEquals(1, primary.sceneReadyPassIndex());
        assertEquals(0, primary.initialColorAttachment());
        assertFalse(primary.canSplitOpaque());
    }

    @Test
    void acceptsProceduralSkyWithNoColorInputInOtherDimensions() {
        var sky = pass("if (depth < 1.0) discard; fragColor = space(worldDir);", 0, 8);
        var present = pass("result = texture(colortex6, uv) + texture(colortex0, uv) * mask;", 64, 0);
        var route = plan(sky, lighting("framebuffer_mainOutput = texelFetch(colortex8, pixel, 0);"), present);
        assertEquals(2, route.sceneReadyPassIndex());
        assertEquals(6, route.initialColorAttachment());
        assertTrue(route.sceneReadyAltSide());
    }

    @Test
    void rejectsDepthMasksAndDiscardedLightingTargets() {
        var mask = pass("""
                float depth = texture(depthtex0, uv).r;
                if (depth < 1.0) { fragColor = texture(colortex1, uv); } else {}
                """, 0, 6);
        var present = pass("fragColor = texture(colortex0, uv) * texture(colortex6, uv).a;", 64, 0);
        var reset = pass("result = texture(colortex0, uv);", 64, 6);
        assertEquals(0, plan(mask, present).sceneReadyPassIndex());
        assertEquals(0, plan(lighting(""), reset, present).sceneReadyPassIndex());
        assertEquals(0, plan(lighting("other = texelFetch(colortex8, pixel, 0);"), present).sceneReadyPassIndex());
    }

    @Test
    void usesLiveInputInsteadOfAccumulatedHistoryEvenWhenHistoryIsTheNextPassSource() {
        var haze = pass("scene = texture(colortex0, uv).rgb * texture(colortex7, uv).a;", 1, 0);
        var temporal = pass("""
                vec3 history_color = texture(colortex5, previous_uv).rgb;
                vec3 current_color = texelFetch(colortex0, pixel, 0).rgb;
                result = mix(history_color, current_color, weight);
                bloom = result * threshold;
                """, 0, 0, 5);
        var resolve = pass("scene = texture(colortex5, uv);", 33, 0);
        assertEquals(0, plan(haze, temporal, resolve).initialColorAttachment());
    }

    @Test
    void excludesAuxiliaryRainAndBloomFromTheScenePath() {
        var transparent = pass("scene = texture(colortex4, uv) * texture(colortex1, uv).a;", 16, 4);
        var temporal = pass("""
                vec3 currentSample = texelFetch(colortex4, pixel, 0).rgb;
                vec3 previousSample = texture(colortex5, previousCoord).rgb;
                result = mix(previousSample, currentSample, weight);
                """, 0, 2, 5);
        var samples = pass("bloom = texture(colortex5, smallUV);", 36, 4);
        var toneMap = pass("""
                float rain = texelFetch(colortex0, pixel, 0).b;
                vec3 color = texelFetch(colortex5, pixel, 0).rgb;
                result = color + rain * texture(colortex4, coord).rgb;
                """, 52, 0);
        assertEquals(4, plan(transparent, temporal, samples, toneMap).initialColorAttachment());
    }

    @Test
    void tracksFragmentImageStoresAndDoesNotReadTheDestinationImplicitly() {
        var store = pass("imageStore(colorimg9, pixel, DoDepthOfField(texture(colortex6, uv)));", 64, 2);
        var resolve = pass("result = texelFetch(colortex9, pixel, 0);", 1 << 9, 0);
        var route = plan(store, resolve);
        assertEquals(6, route.initialColorAttachment());
        assertEquals(1, route.afterDofPassIndex());
        assertEquals(9, route.afterDofColorAttachment());
        assertTrue(route.afterDofAltSide());
    }

    @Test
    void preservesHighAttachmentAndSignedFlipBitForFragmentAndComputeOutputs() {
        var store = new PassInput("compute", null,
                List.of("void main(){ imageStore(colorimg31, pixel, DoDOF(texture(colortex20, uv))); }"),
                false, false, 0, -1, 1 << 20, new int[0]);
        var resolve = pass("outColor = texture(colortex31, uv);", 1 << 31, 17);
        var route = IrisCompositeStagePlanner.plan(List.of(store, resolve), 0, ColourEncoding.LINEAR,
                "void main(){ outColor = texture(colortex17, uv); }");
        assertEquals(20, route.initialColorAttachment());
        assertEquals(1, route.afterDofPassIndex());
        assertEquals(31, route.afterDofColorAttachment());
        assertTrue(route.afterDofAltSide());
        assertFalse(resolve.altBefore(32));
        assertEquals(0, IrisCompositeStagePlanner.detectFinalSceneColorIndex(
                "void main(){ outColor = texture(colortex32, uv); }"));
    }

    @Test
    void ignoresHistoryNamesOnAuxiliaryLayersAndUnusedImageStores() {
        var auxiliary = new PassInput("auxiliary", """
                void dead() { imageStore(colorimg0, pixel, DoDOF(texture(colortex8, uv))); }
                void main() {
                    float previousDepth = texture(colortex4, oldUV).r;
                    vec3 currentNormal = texture(colortex7, uv).rgb;
                    result = mix(texture(colortex4, uv), vec4(currentNormal, previousDepth), weight);
                }
                """, List.of(), false, false, 16, -1, 0, new int[]{4});
        var route = plan(auxiliary, pass("scene = texture(colortex0, uv) + texture(colortex4, uv);", 0, 0));
        assertEquals(0, route.initialColorAttachment());
        assertFalse(route.hasDofPass());
    }
}
