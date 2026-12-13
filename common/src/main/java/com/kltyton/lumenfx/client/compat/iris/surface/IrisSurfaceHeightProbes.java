package com.kltyton.lumenfx.client.compat.iris.surface;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Specialize scalar height taps in parallax loops. The full normal path needs
 * animated water, so relying on a driver to discard the other three channels
 * can repeat all of that work for every step along a ray.
 */
final class IrisSurfaceHeightProbes {
    private static final Pattern NORMAL = Pattern.compile("\\blfxSurf_tex(?:Grad|Lod)?N\\s*\\(");
    private static final Pattern HEIGHT = Pattern.compile("\\s*\\.\\s*[aw]\\b");
    private static final Pattern FUNCTION = Pattern.compile(
            "\\bvec4\\s+([a-zA-Z_]\\w*)\\s*\\(([^(){};#]*)\\)\\s*\\{([^{}#]*)}");
    private static final Pattern ONE_UV = Pattern.compile("\\s*(?:in\\s+)?vec2\\s+\\w+\\s*");
    private static final Pattern RETURN = Pattern.compile("\\breturn\\s+(lfxSurf_tex(?:Grad|Lod)?N)\\s*\\(");
    private static final Pattern CALL = Pattern.compile("\\b([a-zA-Z_]\\w*)\\s*\\(");

    private record Edit(int start, int end, String value) {}
    private record Wrapper(String name, Edit definition) {}

    private IrisSurfaceHeightProbes() {}

    static String apply(String source, String stripped) {
        if (!NORMAL.matcher(stripped).find()) return source;
        Map<String, Wrapper> wrappers = wrappers(source, stripped);
        var changes = new ArrayList<Edit>();
        Set<String> added = new HashSet<>();
        Matcher call = CALL.matcher(stripped);
        Matcher height = HEIGHT.matcher(stripped);
        while (call.find()) {
            String name = call.group(1);
            Wrapper wrapper = wrappers.get(name);
            boolean direct = switch (name) {
                case "lfxSurf_texN", "lfxSurf_texLodN", "lfxSurf_texGradN" -> true;
                default -> false;
            };
            if (!direct && wrapper == null) continue;
            int close = EntitySurfaceShaderSource.matchingParen(stripped, call.end() - 1, stripped.length());
            if (close < 0 || !height.region(close + 1, stripped.length()).lookingAt()) continue;
            if (direct) {
                changes.add(new Edit(call.end(1) - 1, call.end(1), "H"));
            } else {
                if (added.add(name)) changes.add(wrapper.definition());
                changes.add(new Edit(call.start(1), call.end(1), wrapper.name()));
            }
        }
        if (changes.isEmpty()) return source;
        changes.sort(Comparator.comparingInt(Edit::start).reversed());
        StringBuilder result = new StringBuilder(source);
        for (Edit edit : changes) result.replace(edit.start(), edit.end(), edit.value());
        return result.toString();
    }

    // Only clone an unambiguous UV helper ending in a single raw normal read.
    // Keep its atlas math and derivatives verbatim. Complex helpers stay intact.
    private static Map<String, Wrapper> wrappers(String source, String stripped) {
        Map<String, Wrapper> result = new HashMap<>();
        Set<String> seen = new HashSet<>();
        Matcher function = FUNCTION.matcher(stripped);
        while (function.find()) {
            String name = function.group(1);
            if (!seen.add(name)) {
                result.remove(name);
                continue;
            }
            if (!ONE_UV.matcher(function.group(2)).matches()) continue;
            String body = function.group(3);
            Matcher read = RETURN.matcher(body);
            if (!read.find() || body.indexOf("return") != read.start()) continue;
            int close = EntitySurfaceShaderSource.matchingParen(body, read.end() - 1, body.length());
            if (close < 0 || !body.substring(close + 1).trim().equals(";")) continue;
            String alias = "lfxSurf_height_" + name;
            if (stripped.contains(alias)) continue;
            int suffix = function.start(3) + read.end(1) - 1;
            String copy = "\n" + source.substring(function.start(), function.start(1)) + alias
                    + source.substring(function.end(1), suffix) + "H" + source.substring(suffix + 1, function.end()) + "\n";
            result.put(name, new Wrapper(alias, new Edit(function.end(), function.end(), copy)));
        }
        return result;
    }
}
