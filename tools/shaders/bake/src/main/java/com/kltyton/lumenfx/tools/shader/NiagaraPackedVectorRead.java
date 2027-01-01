package com.kltyton.lumenfx.tools.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Cooked SM6 reads ArrayFloat3 components as scalar loads at index * 3 + lane.
 * Keep these word indices. A std430 array of vec3 would instead have a 16-byte stride. */
final class NiagaraPackedVectorRead {
    static final String LOWERING = "array:float3_words";

    private NiagaraPackedVectorRead() { }

    static String lower(String source, String name) {
        String symbol = "\\b" + Pattern.quote(name) + "\\b";
        Pattern declaration = Pattern.compile("\\bBuffer\\s*<\\s*float3\\s*>\\s+" + symbol + "\\s*;");
        Matcher decl = declaration.matcher(source);
        if (!decl.find()) return source;
        if (decl.find()) throw new BakeException("Ambiguous packed Niagara array " + name);

        // Validate the cooked SSA accesses before changing the buffer declaration. A real
        // vector-valued load, a different view or any writes require a separate ABI.
        Pattern scalar = Pattern.compile("(\\b(v_\\d+) = int\\(uint\\((v_\\d+)\\) ([*+]) uint\\(([123])\\)\\);\\s*)"
                + "(v_\\d+) = float4\\(" + symbol + "\\[uint\\(\\2\\)], 0\\.0\\);\\s*"
                + "(v_\\d+) = \\6\\.x;");
        Matcher reads = scalar.matcher(source);
        String helper = "LfxReadArrayWord_" + name;
        StringBuilder result = new StringBuilder();
        int lanes = 0;
        String base = null;
        while (reads.find()) {
            String index = reads.group(2);
            // Optimized shaders that consume only XY omit the Z load. The next
            // multiply starts a fresh vector, still with a three-word stride.
            if (reads.group(4).equals("*")) {
                if (lanes == 1 || !reads.group(5).equals("3"))
                    throw new BakeException("Unsupported packed Niagara array stride " + name);
                base = index;
                lanes = 0;
            } else if (lanes < 1 || lanes >= 3 || !reads.group(5).equals(Integer.toString(lanes))
                    || !reads.group(3).equals(base)) {
                throw new BakeException("Unsupported packed Niagara array indexing " + name);
            }
            String temp = reads.group(6);
            if (Pattern.compile("\\b" + temp + "\\b").matcher(source).results().count() != 3
                    || !Pattern.compile("\\bfloat4\\s+" + temp + "\\s*=").matcher(source).find())
                throw new BakeException("Unsupported packed Niagara vector use " + temp + " in " + name);
            reads.appendReplacement(result, Matcher.quoteReplacement(
                    reads.group(1) + reads.group(7) + " = " + helper + "(uint(" + index + "));"));
            lanes++;
        }
        reads.appendTail(result);
        if (lanes < 2 || Pattern.compile(symbol).matcher(result).results().count() != 1)
            throw new BakeException("Unsupported packed Niagara array access " + name);
        String storage = "StructuredBuffer<float> " + name + ";\n"
                + "float " + helper + "(uint index)\n{\n"
                + "    uint count, stride;\n"
                + "    " + name + ".GetDimensions(count, stride);\n"
                + "    if (index >= count) return 0.0;\n"
                + "    return " + name + "[index];\n"
                + "}";
        return declaration.matcher(result).replaceFirst(Matcher.quoteReplacement(storage));
    }
}
