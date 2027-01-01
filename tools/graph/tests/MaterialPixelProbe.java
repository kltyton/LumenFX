import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.kltyton.lumenfx.client.render.shader.LumenLegacyFragmentShaders;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Locale;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/** Offline conformance probe. Only run against trusted material-fixtures.mjs output. */
public final class MaterialPixelProbe {
    private static final String VERTEX = """
            #version 330
            out vec2 effectUV, effectUV1;
            out vec3 effectPosition;
            out vec4 effectColor, effectParticle, effectCustom;
            uniform vec2 Uv1;
            uniform vec3 Position;
            uniform vec4 Color, Particle, Custom;
            void main() {
                vec2 p = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                effectUV = p;
                effectUV1 = Uv1;
                effectPosition = Position;
                effectColor = Color;
                effectParticle = Particle;
                effectCustom = Custom;
                gl_Position = vec4(p * 2.0 - 1.0, 0.0, 1.0);
            }
            """;
    private static final String HEADER = """
            #version 330
            #define LFX_HAS_SAMPLER0 1
            #define LFX_APPLY_FOG 0
            #define LFX_PIXEL_FOG 0
            #define LFX_FOG_BLEND 0
            #define LFX_DEPTH_PROJECTION 0
            #define LFX_SCENE_DEPTH 0
            """;

    private static int shader(int type, String source) {
        int shader = glCreateShader(type);
        glShaderSource(shader, source);
        glCompileShader(shader);
        if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE)
            throw new IllegalArgumentException(glGetShaderInfoLog(shader));
        return shader;
    }

    private static float[] floats(JsonObject obj, String name, int count) {
        var input = obj.getAsJsonArray(name);
        if (input.size() != count) throw new IllegalArgumentException(name + " invalid length");
        var values = new float[count];
        for (int i = 0; i < count; i++) values[i] = input.get(i).getAsFloat();
        return values;
    }

    private static int block(int program, String name, int binding, float... data) {
        int block = glGetUniformBlockIndex(program, name);
        if (block == GL_INVALID_INDEX) return 0;
        int id = glGenBuffers();
        glBindBufferBase(GL_UNIFORM_BUFFER, binding, id);
        glBufferData(GL_UNIFORM_BUFFER, data, GL_DYNAMIC_DRAW);
        glUniformBlockBinding(program, block, binding);
        return id;
    }

    private static int bind(int program, String name, int unit, JsonObject texture, float exposure) {
        int tx = texture.get("width").getAsInt(), ty = texture.get("height").getAsInt();
        if (tx <= 0 || ty <= 0 || tx > 256 || ty > 256 || unit >= 16) throw new IllegalArgumentException("Texture budget exceeded");
        var texels = floats(texture, "pixels", tx * ty * 4);
        if (name.equals("LfxSceneColor") && (!texture.has("encoding") || !texture.get("encoding").getAsString().equals("capture"))) {
            for (int i = 0; i < texels.length; i++)
                if (i % 4 != 3) texels[i] = (float) Math.pow(Math.max(0f, texels[i]) / (10.0 * exposure), .25);
        }
        int id = glGenTextures();
        glActiveTexture(GL_TEXTURE0 + unit);
        glBindTexture(GL_TEXTURE_2D, id);
        glUniform1i(glGetUniformLocation(program, name), unit);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA32F, tx, ty, 0, GL_RGBA, GL_FLOAT, texels);
        return id;
    }

    private static boolean measure(JsonObject test, int width, int height, int vertex) {
        var material = test.getAsJsonObject("material");
        var body = material.get("custom_glsl").getAsString();
        String source = LumenLegacyFragmentShaders.wrapIfLegacySnippet(null, body);
        if (!source.startsWith("#version 330\n")) throw new IllegalStateException("Unrecognized fragment wrapper");
        boolean depth = material.has("scene_depth") && material.get("scene_depth").getAsBoolean();
        String header = depth ? HEADER.replace("LFX_DEPTH_PROJECTION 0", "LFX_DEPTH_PROJECTION 1")
                .replace("LFX_SCENE_DEPTH 0", "LFX_SCENE_DEPTH 1") : HEADER;
        int fragment = shader(GL_FRAGMENT_SHADER, header + source.substring(source.indexOf('\n') + 1));
        int program = glCreateProgram();
        glAttachShader(program, vertex);
        glAttachShader(program, fragment);
        glLinkProgram(program);
        if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) throw new IllegalStateException(glGetProgramInfoLog(program));
        glUseProgram(program);
        var options = test.getAsJsonObject("options");
        float[] parameters = floats(material, "parameters", 4);
        float time = options.get("time").getAsFloat();
        int frame = block(program, "EffectFrame", 0, time, 0, 0, 0, parameters[0], parameters[1], parameters[2], parameters[3]);
        float[] right = options.has("cameraRight") ? floats(options, "cameraRight", 3) : new float[]{1, 0, 0};
        float[] up = options.has("cameraUp") ? floats(options, "cameraUp", 3) : new float[]{0, 1, 0};
        boolean flip = options.has("flipY") && options.get("flipY").getAsBoolean();
        float exposure = options.has("exposure") ? options.get("exposure").getAsFloat() : 1;
        float[] dt = depth ? floats(options, "depthTransform", 4) : new float[4];
        int view = block(program, "EffectView", 1, right[0], right[1], right[2], flip ? 1 : 0,
                up[0], up[1], up[2], 1f / height, 0, 0, 0, 1f / width, dt[0], dt[1], dt[2], dt[3]);
        int materialView = block(program, "MaterialView", 2, 0, 0, 0, 0, 0, 0, exposure, 0);
        glUniform2fv(glGetUniformLocation(program, "Uv1"), floats(options, "uv1", 2));
        glUniform3fv(glGetUniformLocation(program, "Position"), floats(options, "position", 3));
        glUniform4fv(glGetUniformLocation(program, "Color"), floats(options, "color", 4));
        glUniform4fv(glGetUniformLocation(program, "Particle"), floats(options, "particle", 4));
        glUniform4fv(glGetUniformLocation(program, "Custom"), floats(options, "custom", 4));
        var textures = new ArrayList<Integer>();
        for (String name : material.getAsJsonObject("textures").keySet()) {
            var data = name.equals("Sampler0") && options.has("texture") ? options.getAsJsonObject("texture")
                    : options.getAsJsonObject("textures").getAsJsonObject(name);
            textures.add(bind(program, name, textures.size(), data, exposure));
        }
        if (material.has("scene_color") && material.get("scene_color").getAsBoolean())
            textures.add(bind(program, "LfxSceneColor", textures.size(), options.getAsJsonObject("scene"), exposure));
        if (depth) {
            var input = options.getAsJsonObject("depth");
            if (input.get("width").getAsInt() != width || input.get("height").getAsInt() != height)
                throw new IllegalArgumentException("Depth must match the viewport");
            textures.add(bind(program, "SceneDepthSampler", textures.size(), input, exposure));
        }
        glDrawArrays(GL_TRIANGLES, 0, 3);
        float[] pixels = new float[width * height * 4];
        glReadPixels(0, 0, width, height, GL_RGBA, GL_FLOAT, pixels);
        int error = glGetError();
        if (error != GL_NO_ERROR) throw new IllegalStateException("OpenGL error " + error);
        var expected = floats(test, "expected", pixels.length);
        double max = 0, sum = 0;
        int peak = 0;
        for (int i = 0; i < pixels.length; i++) {
            double diff = Math.abs(pixels[i] - expected[i]);
            if (!Double.isFinite(diff)) throw new IllegalStateException("Non-finite value at " + i);
            if (diff > max) { max = diff; peak = i; }
            sum += diff * diff;
        }
        System.out.printf(Locale.ROOT, "%s count=%d max=%.8g rmse=%.8g peak=%d,%d,%s cpu=%.7g gpu=%.7g%n",
                test.get("name").getAsString(), pixels.length, max, Math.sqrt(sum / pixels.length),
                peak / 4 % width, peak / 4 / width, "RGBA".charAt(peak % 4), expected[peak], pixels[peak]);
        glUseProgram(0);
        for (int id : textures) glDeleteTextures(id);
        glDeleteBuffers(frame);
        glDeleteBuffers(view);
        glDeleteBuffers(materialView);
        glDeleteProgram(program);
        glDeleteShader(fragment);
        return max <= 0.0005;
    }

    public static void main(String[] args) throws Exception {
        if (args.length != 1 || Files.size(Path.of(args[0])) > 16_777_216) throw new IllegalArgumentException("Expected trusted local fixtures");
        var document = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject();
        int width = document.get("width").getAsInt(), height = document.get("height").getAsInt();
        if (width < 1 || height < 1 || width > 256 || height > 256) throw new IllegalArgumentException("Invalid size");
        if (!glfwInit()) throw new IllegalStateException("GLFW unavailable");
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_FOCUSED, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long handle = glfwCreateWindow(1, 1, "offline", 0L, 0L);
        try {
            if (handle == 0L) throw new IllegalStateException("Offscreen context unavailable");
            glfwMakeContextCurrent(handle);
            GL.createCapabilities();
            System.out.println(glGetString(GL_RENDERER) + " / " + glGetString(GL_VERSION));
            glBindVertexArray(glGenVertexArrays());
            glBindFramebuffer(GL_FRAMEBUFFER, glGenFramebuffers());
            int target = glGenRenderbuffers();
            glBindRenderbuffer(GL_RENDERBUFFER, target);
            glRenderbufferStorage(GL_RENDERBUFFER, GL_RGBA32F, width, height);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, target);
            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE)
                throw new IllegalStateException("Incomplete RGBA32F target");
            glViewport(0, 0, width, height);
            int vertex = shader(GL_VERTEX_SHADER, VERTEX);
            boolean ok = true;
            for (var value : document.getAsJsonArray("tests")) ok &= measure(value.getAsJsonObject(), width, height, vertex);
            if (!ok) throw new AssertionError("CPU/GPU maximum absolute error exceeded 5e-4");
        } finally {
            if (handle != 0L) glfwDestroyWindow(handle);
            glfwTerminate();
        }
    }
}
