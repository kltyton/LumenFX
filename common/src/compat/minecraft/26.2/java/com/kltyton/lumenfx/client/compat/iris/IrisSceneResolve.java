package com.kltyton.lumenfx.client.compat.iris;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Some deferred packs still have albedo and sky textures at composite entry. Look for either
 * a live sky/solid merge or a full lighting resolve. The latter also works in dimensions
 * with no sky. In both cases the scene must be consumed before that attachment is reused.
 */
final class IrisSceneResolve {
    private static final Pattern SOLID_TEST = Pattern.compile(
            "(?i)\\bif\\s*\\(\\s*\\w*depth\\w*\\s*<\\s*1(?:\\.0*)?f?\\s*\\)");
    private static final Pattern SKY_CONTENT = Pattern.compile("(?i)\\b\\w*(?:cloud|celestial|starLight|skyColor)\\w*\\b");
    private static final Pattern DISCARD = Pattern.compile("\\s*\\{?\\s*discard\\s*;");
    private static final Pattern SKY_COPY = Pattern.compile(
            "\\s*else\\s*\\{?\\s*([\\w.\\[\\]]+)\\s*=\\s*(?:texelFetch|texture(?:2D|Lod)?)\\s*\\(\\s*(\\w+)\\s*,");
    private static final Pattern EMPTY_SKY = Pattern.compile("\\s*(?:else\\s*\\{\\s*})?\\s*}?\\s*$");
    private static final Pattern DEPTH_SAMPLE = Pattern.compile("(?i)\\bdepthtex\\w*\\b");
    private static final Pattern ALBEDO = Pattern.compile("(?i)\\b\\w*albedo\\b");
    private static final Pattern NORMAL = Pattern.compile("(?i)\\b\\w*normal\\b");
    private static final Pattern LIGHTING = Pattern.compile("(?i)\\b\\w*(?:lighting|sunlight|irradiance|radiance)\\b");
    private static final Pattern SCENE_OUTPUT = Pattern.compile(
            "(?i)\\b(\\w*main_?output|(?:frag|scene|out)_?colou?r|gl_FragData\\[0])\\s*=(?!=)");

    private static final Pattern TEMPORAL_COLOR = Pattern.compile(
            "(?i)\\b(?:lfx_c\\d+_)?(?:prev(?:ious)?|history)_?(?:sample|color|colour|scene)\\b");
    private static final Pattern DIRECT_COLOR = Pattern.compile(
            "(?i)\\b(?:lfx_c\\d+_)?(current_?(?:sample|color|colour|scene)|(?:scene_?)?colou?r|sceneData)"
                    + "\\s*=\\s*(?:texelFetch|texture(?:2D|2DLod|Lod)?)\\s*\\(\\s*"
                    + "(colortex\\d+|gcolor|gaux[1-4])\\b");

    /**
     * A temporal MRT pass can read and write its history buffer in the same pass. Backtracking
     * that attachment alone selects the previous frame. Require a distinct current colour
     * sample and a history read/write pair. Ignore helpers that are unreachable from main.
     */
    static int sceneInput(String main, String reachable, int reads, int writes) {
        if (Integer.bitCount(reads) < 2) return 0;
        int current = 0;
        if ((reads & writes) != 0 && TEMPORAL_COLOR.matcher(reachable).find()) {
            Matcher sample = DIRECT_COLOR.matcher(reachable);
            while (sample.find()) {
                if (sample.group(1).regionMatches(true, 0, "current", 0, 7)) {
                    current |= IrisCompositeStagePlanner.scanColorBufferRefs(sample.group(2));
                }
            }
            if (Integer.bitCount(current) == 1 && (reads & writes & ~current) != 0) return current;
        }

        // A final transfer may also sample masks, exposure or a downsampled bloom texture.
        // Only prefer an unambiguous colour assignment in main over the generic fallback.
        int color = 0;
        Matcher sample = DIRECT_COLOR.matcher(main);
        while (sample.find()) {
            if (!sample.group(1).regionMatches(true, 0, "current", 0, 7)) {
                color |= IrisCompositeStagePlanner.scanColorBufferRefs(sample.group(2));
            }
        }
        return Integer.bitCount(color) == 1 && (color & writes) == 0 ? color : 0;
    }

    private int liveSky;
    private int ready;
    private int scene;

    void observe(int pass, String main, int fragmentWrites, int allWrites, int reads) {
        if (ready != 0) return;
        int sampledSky = liveSky & reads;
        liveSky &= ~allWrites;
        if (main.isEmpty() || Integer.bitCount(fragmentWrites) != 1 || reads == 0) return;
        Matcher depth = SOLID_TEST.matcher(main);
        while (depth.find()) {
            if (DISCARD.matcher(main).region(depth.end(), main.length()).lookingAt()) {
                if (SKY_CONTENT.matcher(main).find()) liveSky |= fragmentWrites;
            } else {
                int open = depth.end();
                while (open < main.length() && Character.isWhitespace(main.charAt(open))) open++;
                if (open == main.length() || main.charAt(open) != '{') continue;
                int end = IrisCompositeStagePlanner.findMatchingBrace(main, open);
                if (end < 0) continue;
                Matcher copy = SKY_COPY.matcher(main).region(end + 1, main.length());
                boolean copiesSky = copy.lookingAt();
                int sky = copiesSky ? IrisCompositeStagePlanner.scanColorBufferRefs(copy.group(2)) : 0;
                if ((reads & ~sky) == 0) continue;
                if ((sky & sampledSky) != 0 || resolvesLighting(main, open, end, copy, sky & reads)) {
                    ready = pass + 1;
                    scene = fragmentWrites;
                    return;
                }
            }
        }
    }

    private static boolean resolvesLighting(String main, int open, int end, Matcher copy, int sky) {
        // A procedural sky may not read a single colour buffer. Other dimensions compile
        // out the sky expression altogether. Depth masks, shadow and reflection helpers
        // alone must never move the scene cutpoint.
        if (sky == 0 && !EMPTY_SKY.matcher(main).region(end + 1, main.length()).lookingAt()) return false;
        if (!DEPTH_SAMPLE.matcher(main).find()
                || !ALBEDO.matcher(main).region(open, end).find()
                || !NORMAL.matcher(main).region(open, end).find()
                || !LIGHTING.matcher(main).region(open, end).find()) return false;
        Matcher output = SCENE_OUTPUT.matcher(main).region(open, end);
        return output.find() && (sky == 0 || output.group(1).equals(copy.group(1)));
    }

    int firstScenePass(int[] writes, int[] reads) {
        if (ready != 0) {
            for (int i = ready; i < writes.length; i++) {
                if ((reads[i] & scene) != 0) return ready;
                if ((writes[i] & scene) != 0) break;
            }
        }
        return 0;
    }
}
