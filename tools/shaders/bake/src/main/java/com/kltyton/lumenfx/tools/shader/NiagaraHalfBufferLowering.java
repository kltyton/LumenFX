package com.kltyton.lumenfx.tools.shader;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.regex.Pattern;

/** Keeps two 16-bit particle components per uint while allowing independent GPU writes. */
final class NiagaraHalfBufferLowering {
    private static final String SOURCE = "Engine/Plugins/FX/Niagara/Shaders/Private/NiagaraEmitterInstanceShader.usf";
    private static final String COOKED_STANDALONE_SOURCE = "Engine/Shaders/Generated/NiagaraEmitterInstance.ush";

    private NiagaraHalfBufferLowering() { }

    static void apply(Path stageRoot) throws IOException {
        Path file = stageRoot.resolve(SOURCE);
        String source = Files.readString(file, StandardCharsets.UTF_8);
        source = replaceDeclaration(source, "Buffer", "InputHalf", "StructuredBuffer");
        source = replaceDeclaration(source, "RWBuffer", "RWOutputHalf", "RWStructuredBuffer");
        source = replaceFunction(source, "float InputDataHalf", """
                float InputDataHalf(int DataSetIndex, int RegisterIdx, int InstanceIdx)
                {
                #if NIAGARA_PARTICLE_PARTIAL_ENABLED
                    uint ElementIndex = RegisterIdx * ComponentBufferSizeWrite + InstanceIdx;
                    uint Packed;
                    InterlockedOr(RWOutputHalf[ElementIndex >> 1], 0u, Packed);
                #else
                    uint ElementIndex = RegisterIdx * ComponentBufferSizeRead + InstanceIdx;
                    uint Packed = InputHalf[ElementIndex >> 1];
                #endif
                    return f16tof32((Packed >> ((ElementIndex & 1) * 16)) & 0xffffu);
                }
                """);
        source = replaceFunction(source, "void OutputDataHalf", """
                void OutputDataHalf(int DataSetIndex, int RegisterIndex, int InstanceIndex, float Value)
                {
                    uint ElementIndex = RegisterIndex * ComponentBufferSizeWrite + InstanceIndex;
                    uint WordIndex = ElementIndex >> 1;
                    uint Shift = (ElementIndex & 1) * 16;
                    uint Mask = 0xffffu << Shift;
                    uint ValueBits = (f32tof16(Value) & 0xffffu) << Shift;
                    uint Expected;
                    InterlockedOr(RWOutputHalf[WordIndex], 0u, Expected);
                    uint Previous;
                    do
                    {
                        uint Updated = (Expected & ~Mask) | ValueBits;
                        InterlockedCompareExchange(RWOutputHalf[WordIndex], Expected, Updated, Previous);
                        if (Previous == Expected) break;
                        Expected = Previous;
                    } while (true);
                }
                """);
        Files.writeString(file, source, StandardCharsets.UTF_8);
    }

    static void applyCookedStandalone(Path stageRoot) throws IOException {
        Path file = stageRoot.resolve(COOKED_STANDALONE_SOURCE);
        String source = Files.readString(file, StandardCharsets.UTF_8);
        boolean inputHalf = hasDeclaration(source, "Buffer", "InputHalf");
        boolean outputHalf = hasDeclaration(source, "RWBuffer", "RWOutputHalf");
        if (!inputHalf && !outputHalf) return;
        if (inputHalf) {
            source = replaceDeclaration(source, "Buffer", "InputHalf", "StructuredBuffer");
            source = replaceIndexedAccess(source, "InputHalf", "lfx_NiagaraReadInputHalf", false);
        }
        if (outputHalf) {
            source = replaceDeclaration(source, "RWBuffer", "RWOutputHalf", "RWStructuredBuffer");
            source = replaceIndexedAccess(source, "RWOutputHalf", "lfx_NiagaraReadOutputHalf", true);
        }
        StringBuilder helpers = new StringBuilder("\n");
        if (inputHalf) helpers.append("""
                float lfx_NiagaraReadInputHalf(uint ElementIndex)
                {
                    uint Packed = InputHalf[ElementIndex >> 1u];
                    return f16tof32((Packed >> ((ElementIndex & 1u) * 16u)) & 0xffffu);
                }
                """);
        if (outputHalf) helpers.append("""

                float lfx_NiagaraReadOutputHalf(uint ElementIndex)
                {
                    uint Packed;
                    InterlockedOr(RWOutputHalf[ElementIndex >> 1u], 0u, Packed);
                    return f16tof32((Packed >> ((ElementIndex & 1u) * 16u)) & 0xffffu);
                }

                void lfx_NiagaraWriteOutputHalf(uint ElementIndex, float Value)
                {
                    uint WordIndex = ElementIndex >> 1u;
                    uint Shift = (ElementIndex & 1u) * 16u;
                    uint Mask = 0xffffu << Shift;
                    uint ValueBits = (f32tof16(Value) & 0xffffu) << Shift;
                    uint Expected;
                    InterlockedOr(RWOutputHalf[WordIndex], 0u, Expected);
                    uint Previous;
                    do
                    {
                        uint Updated = (Expected & ~Mask) | ValueBits;
                        InterlockedCompareExchange(RWOutputHalf[WordIndex], Expected, Updated, Previous);
                        if (Previous == Expected) break;
                        Expected = Previous;
                    } while (true);
                }
                """);
        String declaration = outputHalf ? "RWStructuredBuffer<uint> RWOutputHalf;" : "StructuredBuffer<uint> InputHalf;";
        source = insertAfterDeclaration(source, declaration, helpers.toString());
        Files.writeString(file, source, StandardCharsets.UTF_8);
    }

    private static boolean hasDeclaration(String source, String bufferType, String name) {
        Pattern pattern = Pattern.compile("(?<![A-Za-z0-9_])" + bufferType + "\\s*<\\s*half\\s*>\\s+"
                + Pattern.quote(name) + "\\s*;");
        var matcher = pattern.matcher(source);
        if (!matcher.find()) return false;
        if (matcher.find()) throw new BakeException("Multiple Niagara half buffer declarations: " + name);
        return true;
    }

    private static String replaceIndexedAccess(String source, String name, String readHelper, boolean writable) {
        StringBuilder result = new StringBuilder(source.length() + 1024);
        Pattern access = Pattern.compile("\\b" + Pattern.quote(name) + "\\s*\\[");
        int cursor = 0;
        while (true) {
            var match = access.matcher(source);
            if (!match.find(cursor)) break;
            int open = match.end() - 1;
            int depth = 1;
            int end = open + 1;
            while (end < source.length() && depth != 0) {
                char character = source.charAt(end++);
                if (character == '[') depth++;
                else if (character == ']') depth--;
            }
            if (depth != 0) throw new BakeException("Unterminated Niagara half buffer access " + name);
            String index = source.substring(open + 1, end - 1);
            result.append(source, cursor, match.start());
            if (writable) {
                int operator = end;
                while (operator < source.length() && Character.isWhitespace(source.charAt(operator))) operator++;
                if (operator < source.length() && source.charAt(operator) == '=' &&
                        (operator + 1 >= source.length() || source.charAt(operator + 1) != '=')) {
                    int valueStart = operator + 1;
                    while (valueStart < source.length() && Character.isWhitespace(source.charAt(valueStart))) valueStart++;
                    int statementEnd = source.indexOf(';', valueStart);
                    if (statementEnd < 0) throw new BakeException("Unterminated Niagara half buffer assignment " + name);
                    String value = source.substring(valueStart, statementEnd).trim();
                    if (value.isEmpty()) throw new BakeException("Empty Niagara half buffer assignment " + name);
                    result.append("lfx_NiagaraWriteOutputHalf(").append(index).append(", ").append(value).append(')');
                    cursor = statementEnd;
                    continue;
                }
                if (operator < source.length() && (source.charAt(operator) == '+' || source.charAt(operator) == '-'
                        || source.charAt(operator) == '*' || source.charAt(operator) == '/' || source.charAt(operator) == '%'))
                    throw new BakeException("Unsupported compound Niagara half buffer assignment " + name);
            }
            result.append(readHelper).append('(').append(index).append(')');
            cursor = end;
        }
        result.append(source, cursor, source.length());
        return result.toString();
    }

    private static String insertAfterDeclaration(String source, String declaration, String insertion) {
        int index = source.indexOf(declaration);
        if (index < 0 || source.indexOf(declaration, index + declaration.length()) >= 0)
            throw new BakeException("Niagara half buffer declaration is missing or ambiguous: RWOutputHalf");
        int end = index + declaration.length();
        return source.substring(0, end) + insertion + source.substring(end);
    }

    private static String replaceDeclaration(String source, String original, String name, String target) {
        Pattern pattern = Pattern.compile("(?<![A-Za-z0-9_])" + original + "\\s*<\\s*half\\s*>\\s+" + name + "\\b");
        var matcher = pattern.matcher(source);
        if (!matcher.find()) throw new BakeException("Niagara half buffer declaration is missing: " + name);
        String replacement = target + "<uint> " + name;
        String result = matcher.replaceFirst(replacement);
        if (pattern.matcher(result).find()) throw new BakeException("Multiple Niagara half buffer declarations: " + name);
        return result;
    }

    private static String replaceFunction(String source, String name, String replacement) {
        var definitions = Pattern.compile(Pattern.quote(name) + "\\s*\\([^;{}]*\\)\\s*\\{").matcher(source);
        if (!definitions.find())
            throw new BakeException("Niagara half buffer function is missing or ambiguous: " + name);
        int start = definitions.start(), open = definitions.end() - 1;
        if (definitions.find())
            throw new BakeException("Niagara half buffer function is missing or ambiguous: " + name);
        int depth = 0;
        for (int index = open; index < source.length(); index++) {
            char character = source.charAt(index);
            if (character == '{') depth++;
            else if (character == '}' && --depth == 0)
                return source.substring(0, start) + replacement + source.substring(index + 1);
        }
        throw new BakeException("Unterminated Niagara half buffer function: " + name);
    }
}
