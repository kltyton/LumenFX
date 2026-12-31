package com.kltyton.lumenfx.tools.shader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Lowers the barrier-free dispatch regions emitted by CookedDxilComputeLifter. A wide
 * switch joins every case at once, which forces the driver to process the Cartesian
 * product of live temporaries and switch edges. Keep the original block bodies and
 * edge copies. A forward jump can fall through the remaining guards immediately.
 * Only intervals containing a backward edge need a loop.
 */
final class NiagaraBlockDispatch {
    private static final int MIN_CASES = 16;
    private static final Pattern LOOP = Pattern.compile("\\[allow_uav_condition] while \\(_bb != (\\d{1,7})\\)");
    private static final Pattern CASE = Pattern.compile("case (\\d{1,7}): // %\\d+");
    private static final Pattern JUMP = Pattern.compile("_bb = (\\d{1,7});");
    private static final Pattern CONDITION = Pattern.compile("if \\(v_\\d+\\)");
    private static final Pattern UNSAFE = Pattern.compile(
            "\\b(?:\\w*Barrier\\w*|Interlocked\\w*|Wave\\w*|QuadRead\\w*|RW\\w*|groupshared|discard|"
                    + "break|case|continue|default|do|else|for|if|return|switch|while|_bb)\\b|[{}#]");

    private NiagaraBlockDispatch() { }

    static void stage(Path include) throws IOException {
        String source = Files.readString(include, StandardCharsets.UTF_8);
        String lowered = lower(source);
        if (!source.equals(lowered)) Files.writeString(include, lowered, StandardCharsets.UTF_8);
    }

    static String lower(String source) {
        if (!source.startsWith("// Cooked SM6 Niagara GPU Compute Shader: ") || !source.contains("switch (_bb)")) {
            return source;
        }
        String[] lines = source.split("\n", -1);
        var result = new StringBuilder(source.length());
        int copy = 0;
        for (int i = 0; i + 5 < lines.length; i++) {
            var match = LOOP.matcher(lines[i].strip());
            if (!match.matches() || !at(lines, i + 1, "{") || !at(lines, i + 2, "switch (_bb)")
                    || !at(lines, i + 3, "{")) continue;
            int exit = Integer.parseInt(match.group(1));
            int cursor = i + 4;
            var blocks = new ArrayList<Block>();
            while (cursor + 3 < lines.length) {
                var label = CASE.matcher(lines[cursor].strip());
                if (!label.matches() || !at(lines, cursor + 1, "{")) break;
                int id = Integer.parseInt(label.group(1));
                if (!blocks.isEmpty() && id != blocks.get(0).id + blocks.size()) break;
                int start = cursor + 2, end = start;
                while (end < lines.length && !at(lines, end, "break;")) end++;
                if (!at(lines, end + 1, "}")) break;
                Block block = parse(lines, id, start, end, blocks.isEmpty() ? id : blocks.get(0).id, exit);
                if (block == null) break;
                blocks.add(block);
                cursor = end + 2;
            }
            if (blocks.size() < MIN_CASES || blocks.get(0).id + blocks.size() != exit
                    || !at(lines, cursor, "default: _bb = " + exit + "; break;")
                    || !at(lines, cursor + 1, "}") || !at(lines, cursor + 2, "}")) continue;
            while (copy < i) result.append(lines[copy++]).append('\n');
            emit(result, lines[i].substring(0, lines[i].indexOf('[')), blocks, exit);
            copy = cursor + 3;
            i = copy - 1;
        }
        if (copy == 0) return source;
        while (copy < lines.length) {
            result.append(lines[copy++]);
            if (copy < lines.length) result.append('\n');
        }
        return result.toString();
    }

    private record Block(int id, int earliestTarget, String body) { }

    /** Accept only a final literal jump or the lifter's two-arm terminator, with a jump on both paths. */
    private static Block parse(String[] lines, int id, int start, int end, int first, int exit) {
        int i = start;
        while (i < end && !UNSAFE.matcher(lines[i]).find()) i++;
        if (i >= end) return null;
        int target;
        if (i == end - 1) {
            target = target(lines[i], exit);
        } else {
            if (!CONDITION.matcher(lines[i].strip()).matches() || !at(lines, ++i, "{")) return null;
            i++;
            while (i < end && !UNSAFE.matcher(lines[i]).find()) i++;
            if (i >= end) return null;
            int yes = target(lines[i++], exit);
            if (!at(lines, i++, "}") || !at(lines, i++, "else") || !at(lines, i++, "{")) return null;
            while (i < end && !UNSAFE.matcher(lines[i]).find()) i++;
            if (i != end - 2 || !at(lines, i + 1, "}")) return null;
            target = Math.min(yes, target(lines[i], exit));
        }
        if (target < first) return null;
        var body = new StringBuilder();
        for (int j = start; j < end; j++) body.append(lines[j]).append('\n');
        return new Block(id, target, body.toString());
    }

    private static int target(String line, int exit) {
        var jump = JUMP.matcher(line.strip());
        if (!jump.matches()) return -1;
        int id = Integer.parseInt(jump.group(1));
        return id <= exit ? id : -1;
    }

    private static boolean at(String[] lines, int index, String expected) {
        return index < lines.length && lines[index].strip().equals(expected);
    }

    private static void emit(StringBuilder out, String indent, List<Block> blocks, int exit) {
        int first = blocks.get(0).id;
        int[] ends = new int[blocks.size()];
        for (Block b : blocks) {
            if (b.earliestTarget <= b.id) ends[b.earliestTarget - first] = b.id + 1;
        }
        out.append(indent).append("if (_bb < ").append(first).append(" || _bb >= ").append(exit)
                .append(") { _bb = ").append(exit).append("; }\n");
        int until = 0;
        for (Block b : blocks) {
            if (until == 0 && ends[b.id - first] != 0) {
                until = ends[b.id - first];
                // Merge overlapping intervals. No later block can jump into a loop we have left.
                for (int j = b.id + 1; j < until; j++) until = Math.max(until, ends[j - first]);
                out.append(indent).append("[allow_uav_condition] while (_bb >= ").append(b.id)
                        .append(" && _bb < ").append(until).append(") {\n");
            }
            out.append(indent).append("if (_bb == ").append(b.id).append(") {\n")
                    .append(b.body).append(indent).append("}\n");
            if (until == b.id + 1) {
                out.append(indent).append("}\n");
                until = 0;
            }
        }
    }
}
