package com.kltyton.lumenfx.client.compat.iris;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Some deferred packs still have albedo and sky textures at composite entry. A depth-masked
 * sky pass alone is insufficient evidence: the solid pass must copy that same, still-live
 * texture into the uncovered pixels of a scene buffer that is subsequently consumed.
 */
final class IrisSceneResolve {
    private static final Pattern SOLID_TEST = Pattern.compile(
            "(?i)\\bif\\s*\\(\\s*\\w*depth\\w*\\s*<\\s*1(?:\\.0*)?f?\\s*\\)");
    private static final Pattern SKY_CONTENT = Pattern.compile("(?i)\\b\\w*(?:cloud|celestial|starLight|skyColor)\\w*\\b");
    private static final Pattern DISCARD = Pattern.compile("\\s*\\{?\\s*discard\\s*;");
    private static final Pattern SKY_COPY = Pattern.compile(
            "\\s*else\\s*\\{?\\s*[\\w.\\[\\]]+\\s*=\\s*(?:texelFetch|texture(?:2D|Lod)?)\\s*\\(\\s*(\\w+)\\s*,");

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
            } else if (sampledSky != 0 && (reads & ~sampledSky) != 0) {
                int open = depth.end();
                while (open < main.length() && Character.isWhitespace(main.charAt(open))) open++;
                if (open == main.length() || main.charAt(open) != '{') continue;
                int end = IrisCompositeStagePlanner.findMatchingBrace(main, open);
                if (end < 0) continue;
                Matcher copy = SKY_COPY.matcher(main).region(end + 1, main.length());
                if (copy.lookingAt() && (IrisCompositeStagePlanner.scanColorBufferRefs(copy.group(1)) & sampledSky) != 0) {
                    ready = pass + 1;
                    scene = fragmentWrites;
                    return;
                }
            }
        }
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
