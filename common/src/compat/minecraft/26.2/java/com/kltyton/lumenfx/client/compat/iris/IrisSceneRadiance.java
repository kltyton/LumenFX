package com.kltyton.lumenfx.client.compat.iris;

import java.util.List;
import java.util.regex.Pattern;
import org.jspecify.annotations.Nullable;

/** Recognizes the pack's own conversion of linear overlay albedo into adapted scene radiance. */
public record IrisSceneRadiance(String sampler, float multiplier) {
    private static final Pattern OVERLAY = Pattern.compile(
            "\\bfloat\\s+(\\w+)\\s*=\\s*texelFetch\\s*\\(\\s*(\\w+)\\s*,\\s*ivec2\\s*\\(\\s*0\\s*,\\s*0\\s*\\)"
            + "\\s*,\\s*0\\s*\\)\\s*\\.x\\s*;\\s*\\w+\\s*=\\s*GammaToLinear\\s*\\(\\s*texelFetch\\s*\\("
            + "[^;]{1,256}?\\)\\s*\\.rgb\\s*\\)\\s*\\*\\s*\\(\\s*\\1\\s*\\*\\s*([0-9]+\\.[0-9]+)\\s*\\)\\s*;");

    public static @Nullable IrisSceneRadiance detect(List<IrisCompositeStagePlanner.PassInput> passes) {
        IrisSceneRadiance found = null;
        for (var pass : passes) {
            String source = pass.fragmentSource();
            if (source == null || !source.contains("GammaToLinear") || !source.contains("texelFetch")) continue;
            var match = OVERLAY.matcher(IrisCompositeStagePlanner.stripComments(source));
            while (match.find()) {
                float multiplier = Float.parseFloat(match.group(3));
                if (!(multiplier > 0 && multiplier <= 1)) return null;
                var candidate = new IrisSceneRadiance(match.group(2), multiplier);
                if (found != null && !found.equals(candidate)) return null;
                found = candidate;
            }
        }
        return found;
    }
}
