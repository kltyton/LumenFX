import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.render.compute.ComputeAccess;
import com.kltyton.lumenfx.client.render.compute.ShaderBinding;
import com.kltyton.lumenfx.client.render.compute.ShaderCapabilities;
import com.kltyton.lumenfx.client.render.compute.ShaderProgram;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.nio.file.StandardOpenOption;
import java.security.MessageDigest;
import java.util.Arrays;
import java.util.HexFormat;
import org.lwjgl.Version;
import org.lwjgl.util.shaderc.Shaderc;

/** Offline compiler for trusted local graph outputs. No tool or cache is loaded by Minecraft. */
public final class ValidateMaterial {
    private final Path output;
    private final Path cache;
    private final String validator;
    private final long compiler;

    public static void main(String[] args) throws Exception {
        if (args.length < 3 || args.length > 4)
            throw new IllegalArgumentException("Expected graph output, new output folder, spirv-val and optional cache folder");
        Path file = Path.of(args[0]);
        if (Files.size(file) > 4 * 1024 * 1024) throw new IOException("Input exceeds 4 MiB");
        var root = JsonParser.parseString(Files.readString(file)).getAsJsonObject();
        var tool = new ValidateMaterial(args);
        try {
            if (root.has("format") && root.get("format").getAsString().equals("lumenfx.compute")) {
                tool.kernel(root);
            } else {
                for (var entry : root.getAsJsonObject("materials").entrySet()) {
                    String name = checkedName(entry.getKey());
                    String body = entry.getValue().getAsJsonObject().get("custom_glsl").getAsString();
                    String source = LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, body);
                    for (int fog = 0; fog <= 1; fog++) {
                        tool.build(name + "-fog" + fog, source, false, fog);
                        if (body.startsWith("#version 330\n"))
                            tool.build(name + "-vk-fog" + fog, source, true, fog);
                    }
                }
            }
        } finally {
            Shaderc.shaderc_compiler_release(tool.compiler);
        }
    }

    private ValidateMaterial(String[] args) throws IOException {
        output = Files.createDirectory(Path.of(args[1]));
        validator = args[2];
        cache = args.length == 4 ? Files.createDirectories(Path.of(args[3])) : null;
        compiler = Shaderc.shaderc_compiler_initialize();
        if (compiler == 0) throw new IOException("shaderc compiler unavailable");
    }

    private static String checkedName(String name) {
        if (!name.matches("[a-zA-Z][a-zA-Z0-9_]{0,63}")) throw new IllegalArgumentException("Invalid name");
        return name;
    }

    private void kernel(JsonObject doc) throws Exception {
        String name = checkedName(doc.get("name").getAsString());
        if (doc.get("version").getAsInt() != 1 || !doc.get("workgroup").toString().equals("[64,1,1]"))
            throw new IOException("Unknown compute ABI");
        String glsl = doc.get("opengl").getAsString();
        byte[] gl = build(name + "-gl", glsl, false, -1);
        byte[] vk = build(name + "-vk", doc.get("vulkan").getAsString(), true, -1);
        ShaderProgram program = ShaderProgram.builder(name).openglSpirv(gl).vulkanSpirv(vk)
                .openglEntryPoint("main").vulkanEntryPoint("main")
                .workgroup(64, 1, 1).capabilities(new ShaderCapabilities(false, false, false, true))
                .binding(new ShaderBinding.UniformBuffer("GraphFrame", 0, 0, 0))
                .binding(new ShaderBinding.StorageBuffer("GraphPrevious", ComputeAccess.READ_ONLY, 0, 1, 1))
                .binding(new ShaderBinding.StorageBuffer("GraphNext", ComputeAccess.WRITE_ONLY, 0, 2, 2))
                .build();
        Files.writeString(output.resolve(name + "-gl.comp"), glsl, StandardOpenOption.CREATE_NEW);
        System.out.println(program.name() + " ShaderProgram accepted, workgroup " + program.workgroupX()
                + ", bindings " + program.bindings().size());
    }

    // Include every code-affecting flag, stage and backend in the key. Validate the
    // cached module digest and rerun spirv-val even when shaderc is skipped.
    private byte[] build(String id, String source, boolean vk, int fog) throws Exception {
        String target = vk ? "vulkan1.2" : "opengl4.5";
        String signature = "lfx-graph-v1\n" + Version.getVersion() + "\n" + target + "\n" + fog + "\n" + source;
        var digest = MessageDigest.getInstance("SHA-256");
        String key = HexFormat.of().formatHex(digest.digest(signature.getBytes(StandardCharsets.UTF_8)));
        Path entry = cache == null ? null : cache.resolve(key + ".bin");
        byte[] bytes = null;
        if (entry != null && Files.isRegularFile(entry, LinkOption.NOFOLLOW_LINKS)
                && Files.size(entry) <= 4 * 1024 * 1024 && Files.size(entry) >= 52) {
            byte[] data = Files.readAllBytes(entry);
            byte[] payload = Arrays.copyOfRange(data, 32, data.length);
            if (MessageDigest.isEqual(Arrays.copyOf(data, 32), digest.digest(payload))) bytes = payload;
        }
        boolean hit = bytes != null;
        if (!hit) bytes = compile(id, source, vk, fog);
        Path path = output.resolve(id + ".spv");
        Files.write(path, bytes, StandardOpenOption.CREATE_NEW);
        int status = new ProcessBuilder(validator, "--target-env", target, path.toString()).inheritIO().start().waitFor();
        if (status != 0) throw new IOException("spirv-val failed for " + id + ", exit " + status);
        if (!hit && entry != null) {
            Path tmp = Files.createTempFile(cache, "graph-", ".tmp");
            try {
                Files.write(tmp, digest.digest(bytes));
                Files.write(tmp, bytes, StandardOpenOption.APPEND);
                Files.move(tmp, entry, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } finally { Files.deleteIfExists(tmp); }
        }
        System.out.println(id + " " + target + " " + bytes.length + " bytes, validated, cache " + (hit ? "hit" : "miss"));
        return bytes;
    }

    private byte[] compile(String id, String source, boolean vk, int fog) throws IOException {
        long options = Shaderc.shaderc_compile_options_initialize();
        if (options == 0) throw new IOException("shaderc options unavailable");
        try {
            Shaderc.shaderc_compile_options_set_target_env(options,
                    vk ? Shaderc.shaderc_target_env_vulkan : Shaderc.shaderc_target_env_opengl,
                    vk ? Shaderc.shaderc_env_version_vulkan_1_2 : Shaderc.shaderc_env_version_opengl_4_5);
            boolean fragment = fog >= 0;
            if (fragment) {
                Shaderc.shaderc_compile_options_set_auto_bind_uniforms(options, true);
                Shaderc.shaderc_compile_options_set_auto_map_locations(options, true);
                Shaderc.shaderc_compile_options_add_macro_definition(options, "LFX_HAS_SAMPLER0", "1");
                Shaderc.shaderc_compile_options_add_macro_definition(options, "LFX_APPLY_FOG", Integer.toString(fog));
                Shaderc.shaderc_compile_options_add_macro_definition(options, "LFX_PIXEL_FOG", "0");
                Shaderc.shaderc_compile_options_add_macro_definition(options, "LFX_FOG_BLEND", "2");
            }
            long result = Shaderc.shaderc_compile_into_spv(compiler, source,
                    fragment ? Shaderc.shaderc_fragment_shader : Shaderc.shaderc_compute_shader,
                    id + (fragment ? ".frag" : ".comp"), "main", options);
            if (result == 0) throw new IOException(id + " shaderc returned no result");
            try {
                if (Shaderc.shaderc_result_get_compilation_status(result) != Shaderc.shaderc_compilation_status_success)
                    throw new IOException(id + " " + Shaderc.shaderc_result_get_error_message(result));
                var buffer = Shaderc.shaderc_result_get_bytes(result);
                if (buffer == null) throw new IOException("Missing SPIR-V data");
                byte[] bytes = new byte[buffer.remaining()];
                buffer.get(bytes);
                return bytes;
            } finally { Shaderc.shaderc_result_release(result); }
        } finally { Shaderc.shaderc_compile_options_release(options); }
    }
}
