package com.kltyton.lumenfx.tools.shader;

import java.util.Map;

/** Standalone Java test. Compiles with NiagaraBlockDispatch alone, without UE, DXC or a GL context. */
public final class NiagaraBlockDispatchTest {
    private static final String HEADER = "// Cooked SM6 Niagara GPU Compute Shader: test\n";

    private NiagaraBlockDispatchTest() { }

    public static void main(String[] args) {
        String straight = dispatcher(16, Map.of());
        String linear = NiagaraBlockDispatch.lower(straight);
        require(!linear.contains("while") && !linear.contains("switch"), "forward edges");
        require(linear.contains("if (_bb < 3 || _bb >= 19) { _bb = 19; }"), "invalid entry");
        for (int i = 3; i < 19; i++) {
            require(linear.contains("if (_bb == " + i + ") {\n" + body(i, i + 1) + "}"), "body " + i);
        }

        // Nested, partially overlapping and disjoint intervals including a self-edge.
        String loops = dispatcher(16, Map.of(8, 4, 7, 5, 11, 8, 13, 13, 18, 15));
        String guarded = NiagaraBlockDispatch.lower(loops);
        require(guarded.split("while ", -1).length == 4, "merged intervals");
        for (String condition : new String[]{"_bb >= 4 && _bb < 12", "_bb >= 13 && _bb < 14", "_bb >= 15 && _bb < 19"}) {
            require(guarded.contains("while (" + condition + ") {"), condition);
        }
        require(guarded.contains(body(8, 4)), "edge-specific PHI copies");
        unchanged(guarded);
        unchanged(dispatcher(15, Map.of()));
        unchanged(loops.substring(HEADER.length()));
        unchanged(loops.replace("case 5:", "case 3:"));
        unchanged(loops.replace("_bb = 4;", "_bb = 2;"));
        unchanged(loops.replace("_bb = 9;", "_bb = 20;"));
        unchanged(loops.replace("_bb = 9;", "v_1 = 9;"));
        unchanged(loops.replace("default: _bb = 19;", "default: _bb = 0;"));
        for (String operation : new String[]{"GroupMemoryBarrierWithGroupSync();", "WaveReadLaneAt(v_3, 0);",
                "InterlockedAdd(v_3, 1);", "continue;", "return;", "#if X", "v_4 = _bb;"}) {
            unchanged(loops.replace("v_8 = 8;", operation));
        }

        String mixed = dispatcher(5, Map.of()) + straight + loops + "end";
        require(NiagaraBlockDispatch.lower(mixed).equals(dispatcher(5, Map.of()) + linear + guarded + "end"),
                "multiple dispatches with a small unchanged prefix and a trailing statement");
    }

    private static String dispatcher(int count, Map<Integer, Integer> backward) {
        int exit = count + 3;
        var s = new StringBuilder(HEADER).append("[allow_uav_condition] while (_bb != ")
                .append(exit).append(")\n{\nswitch (_bb)\n{\n");
        for (int k = 3; k < exit; k++) {
            s.append("case ").append(k).append(": // %").append(k).append("\n{\n")
                    .append(body(k, backward.getOrDefault(k, k + 1))).append("break;\n}\n");
        }
        return s.append("default: _bb = ").append(exit).append("; break;\n}\n}\n").toString();
    }

    private static String body(int id, int next) {
        String assign = "v_" + id + " = " + id + ";\n";
        if (next == id + 1) return assign + "_bb = " + next + ";\n";
        return assign + "if (v_1)\n{\nv_2 = v_3;\n_bb = " + next + ";\n}\nelse\n{\nv_2 = v_4;\n_bb = "
                + (id + 1) + ";\n}\n";
    }

    private static void unchanged(String source) {
        require(source.equals(NiagaraBlockDispatch.lower(source)), "unsafe, small or noncanonical input changed");
    }

    private static void require(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
    }
}
