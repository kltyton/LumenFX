package com.kltyton.lumenfx.tools.shader;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Set;

/** Headless bake checks for packed, read-only Niagara ArrayFloat3 input. */
public final class NiagaraPackedVectorReadTest {
    private static final String BUFFER = "Pick_ArrayReadBuffer";
    private static final String SOURCE = """
            Buffer<float3> Pick_ArrayReadBuffer;
            float4 v_343 = float4(0,0,0,0);
            float4 v_346 = float4(0,0,0,0);
            float4 v_349 = float4(0,0,0,0);
            v_339 = max(v_286, 0);
            v_340 = min(v_339, v_338);
            v_341 = int(uint(v_340) * uint(3));
            v_343 = float4(Pick_ArrayReadBuffer[uint(v_341)], 0.0);
            v_344 = v_343.x;
            v_345 = int(uint(v_341) + uint(1));
            v_346 = float4(Pick_ArrayReadBuffer[uint(v_345)], 0.0);
            v_347 = v_346.x;
            v_348 = int(uint(v_341) + uint(2));
            v_349 = float4(Pick_ArrayReadBuffer[uint(v_348)], 0.0);
            v_350 = v_349.x;
            """;

    private NiagaraPackedVectorReadTest() { }

    public static void main(String[] args) throws IOException {
        String lowered = NiagaraPackedVectorRead.lower(SOURCE, BUFFER);
        check(lowered.contains("StructuredBuffer<float> " + BUFFER + ";"), "storage");
        check(lowered.contains("if (index >= count) return 0.0;"), "invalid scalar index");
        for (String line : SOURCE.lines().filter(s -> s.matches("v_\\d+ = (min|max|int).*")).toList())
            check(lowered.contains(line), line);
        for (int lane = 0; lane < 3; lane++) {
            int index = lane == 0 ? 341 : 342 + lane * 3;
            check(lowered.contains("v_" + (344 + lane * 3) + " = LfxReadArrayWord_" + BUFFER + "(uint(v_" + index + "));"),
                    "word " + lane);
        }
        String xy = SOURCE.substring(0, SOURCE.indexOf("v_348 ="));
        String second = SOURCE.substring(SOURCE.indexOf("float4 v_343")).replace("v_3", "v_4");
        for (String input : new String[]{xy, xy + second, SOURCE + second.substring(0, second.indexOf("v_448 ="))}) {
            String result = NiagaraPackedVectorRead.lower(input, BUFFER);
            check(result.contains("v_347 = LfxReadArrayWord_" + BUFFER + "(uint(v_345));"), "XY load");
            check(result.contains("v_350 = LfxReadArrayWord_") == input.contains("v_350 ="), "first Z");
            check(result.contains("v_450 = LfxReadArrayWord_") == input.contains("v_450 ="), "next Z");
        }
        reject(xy.substring(0, xy.indexOf("v_345 =")));
        reject(xy.replace("uint(1)", "uint(2)"));
        reject(xy + second.replace("uint(3)", "uint(1)"));
        reject(xy + second.replace("v_441) + uint(1)", "v_341) + uint(1)"));
        reject(SOURCE.replace(".x", ".y"));
        reject(SOURCE.replace("uint(3)", "uint(4)"));
        reject(SOURCE.replace("v_341) + uint(2)", "v_340) + uint(2)"));
        reject(SOURCE + "v_352 = v_343.z;");
        reject(SOURCE + "float3 position = Pick_ArrayReadBuffer[1];");

        Path file = Files.createTempFile("array-float3-", ".ush");
        try {
            for (int width = 1; width <= 4; width++) {
                String type = width == 1 ? "float" : "float" + width;
                String source = SOURCE.replace("Buffer<float3>", "Buffer<" + type + ">");
                Files.writeString(file, source);
                JsonObject descriptor = binding(file, width, false, false);
                int stride = descriptor.get("stride_bytes").getAsInt();
                check(stride == (width == 3 ? 4 : 4 * width), "stride " + width);
                check(descriptor.has("niagara_buffer_lowering") == (width == 3), "lowering " + width);
                if (width != 3) check(source.equals(NiagaraPackedVectorRead.lower(source, BUFFER)), "other width");
                else {
                    check(!descriptor.get("uav").getAsBoolean(), "read only");
                    // The registry appends one default vector after the last real element.
                    float[] words = {1,2,3, 4,5,6, 7,8,9, 10,11,12, -1,-2,-3};
                    for (int index : new int[]{-1, 0, 1, 2, 3, 4, 100}) {
                        int selected = Math.clamp(index, 0, 3);
                        for (int lane = 0; lane < 3; lane++)
                            check(words[(selected * 3 + lane) * stride / Float.BYTES] == 3 * selected + lane + 1, "tail");
                    }
                    for (int lane = 0; lane < 3; lane++)
                        check(words[(4 * 3 + lane) * stride / Float.BYTES] == -lane - 1, "default");
                }
            }
            Files.writeString(file, SOURCE);
            rejectBinding(file, true, false);
            rejectBinding(file, false, true);
            Files.writeString(file, SOURCE.replace("Buffer<float3>", "RWBuffer<float3>"));
            rejectBinding(file, false, false);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    private static JsonObject binding(Path file, int width, boolean writable, boolean shared) {
        JsonObject stage = new JsonObject(), program = new JsonObject(), di = new JsonObject(), data = new JsonObject();
        di.addProperty("class", "NiagaraDataInterfaceArrayFloat" + (width == 1 ? "" : width));
        di.addProperty("shader_symbol", "Pick");
        di.addProperty("interface_id", "array");
        di.addProperty("array_writable", writable);
        data.addProperty("components", width);
        data.addProperty("integer", false);
        di.add("array_data", data);
        JsonArray interfaces = new JsonArray();
        interfaces.add(di);
        program.add("interfaces", interfaces);
        NiagaraShaderStages.addArrayBuffers(stage, program, file, shared ? Set.of("array") : Set.of());
        return stage.getAsJsonArray("resources").get(0).getAsJsonObject();
    }

    private static void rejectBinding(Path file, boolean writable, boolean shared) {
        try {
            binding(file, 3, writable, shared);
            throw new AssertionError("accepted writable array");
        } catch (BakeException expected) {
            check(expected.getMessage().contains(BUFFER), expected.getMessage());
        }
    }

    private static void reject(String source) {
        try {
            NiagaraPackedVectorRead.lower(source, BUFFER);
            throw new AssertionError("accepted an unverified load");
        } catch (BakeException expected) {
            check(expected.getMessage().contains(BUFFER), expected.getMessage());
        }
    }

    private static void check(boolean ok, String message) {
        if (!ok) throw new AssertionError(message);
    }
}
