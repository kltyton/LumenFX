package com.kltyton.lumenfx.tools.shader;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Cooked SM6 reads an ArrayFloat3 as three scalar loads at index * 3 + lane.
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
        int count = 0;
        String base = null;
        while (reads.find()) {
            int lane = count % 3;
            String index = reads.group(2);
            if (lane == 0) base = index;
            if (!reads.group(4).equals(lane == 0 ? "*" : "+")
                    || !reads.group(5).equals(lane == 0 ? "3" : Integer.toString(lane))
                    || (lane != 0 && !reads.group(3).equals(base)))
                throw new BakeException("Unsupported packed Niagara array indexing " + name);
            String temp = reads.group(6);
            if (Pattern.compile("\\b" + temp + "\\b").matcher(source).results().count() != 3
                    || !Pattern.compile("\\bfloat4\\s+" + temp + "\\s*=").matcher(source).find())
                throw new BakeException("Unsupported packed Niagara vector use " + temp + " in " + name);
            reads.appendReplacement(result, Matcher.quoteReplacement(
                    reads.group(1) + reads.group(7) + " = " + helper + "(uint(" + index + "));"));
            count++;
        }
        reads.appendTail(result);
        if (count == 0 || count % 3 != 0 || Pattern.compile(symbol).matcher(result).results().count() != 1)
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
