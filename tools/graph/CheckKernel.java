import com.google.gson.Gson;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import org.lwjgl.opengl.GL;
import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL43C.*;

/** Standalone GPU reference runner. Only use compiler outputs from a trusted local workspace. */
public final class CheckKernel {
    public static void main(String[] args) throws Exception {
        if (args.length != 3 && args.length != 4)
            throw new IllegalArgumentException("Expected local .lfxkernel, frame count, new output file and optional new .lfkc");
        JsonObject doc = JsonParser.parseString(Files.readString(Path.of(args[0]))).getAsJsonObject();
        int frames = Integer.parseInt(args[1]);
        int count = doc.get("count").getAsInt(), steps = doc.get("steps").getAsInt();
        if (!"lumenfx.compute".equals(doc.get("format").getAsString()) || doc.get("version").getAsInt() != 1
                || frames < 1 || frames > 600 || count < 1 || count > 65536 || steps < 1 || steps > 8)
            throw new IllegalArgumentException("Invalid kernel extent");
        int center = count / 2;
        if (doc.has("grid")) {
            var grid = doc.getAsJsonArray("grid");
            if (grid.size() != 3) throw new IllegalArgumentException("Expected a 3-axis grid");
            int w = grid.get(0).getAsInt(), h = grid.get(1).getAsInt(), d = grid.get(2).getAsInt();
            if (w < 1 || h < 1 || d < 1 || w > count || h > count || d > count || (long) w * h * d != count)
                throw new IllegalArgumentException("Invalid grid size");
            center = w / 2 + w * (h / 2 + h * (d / 2));
        }
        String source = doc.get("opengl").getAsString();
        ByteBuffer cache = null;
        if (args.length == 4) {
            Path target = Path.of(args[3]);
            if (target.toAbsolutePath().normalize().equals(Path.of(args[2]).toAbsolutePath().normalize())
                    || Files.exists(target)) throw new IllegalArgumentException("Cache requires a separate new file");
            long bytes = 56 + (frames + 1L) * count * 16 + 32;
            if (bytes > 32 * 1024 * 1024) throw new IllegalArgumentException("Cache exceeds 32 MiB");
            cache = ByteBuffer.allocate((int) bytes).order(ByteOrder.LITTLE_ENDIAN);
            cache.putInt(0x434b464c).putInt(1).putInt(count).putInt(steps).putInt(frames).putInt(60);
            cache.put(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8)));
        }
        if (!glfwInit()) throw new IllegalStateException("GLFW initialization failed");
        try {
            glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 4);
            glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
            glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
            long window = glfwCreateWindow(16, 16, "LumenFX offline compute", 0, 0);
            if (window == 0) throw new IllegalStateException("OpenGL 4.3 required");
            try {
                glfwMakeContextCurrent(window);
                GL.createCapabilities();
                System.out.println(glGetString(GL_RENDERER) + ", " + glGetString(GL_VERSION));
                float[] result = run(source, count, frames, steps, center, cache);
                Files.writeString(Path.of(args[2]), new Gson().toJson(result), StandardOpenOption.CREATE_NEW);
                if (cache != null) {
                    MessageDigest digest = MessageDigest.getInstance("SHA-256");
                    digest.update(cache.array(), 0, cache.position());
                    cache.put(digest.digest());
                    if (cache.hasRemaining()) throw new IllegalStateException("Incomplete simulation cache");
                    Files.write(Path.of(args[3]), cache.array(), StandardOpenOption.CREATE_NEW);
                }
                System.out.println("Read " + count + " vec4 values after " + frames * steps + " dispatches");
            } finally {
                GL.setCapabilities(null);
                glfwDestroyWindow(window);
            }
        } finally { glfwTerminate(); }
    }

    private static float[] run(String glsl, int count, int frames, int steps, int center, ByteBuffer cache) {
        int shader = glCreateShader(GL_COMPUTE_SHADER), program = glCreateProgram();
        int uniform = glGenBuffers(), src = glGenBuffers(), dst = glGenBuffers();
        try {
            glShaderSource(shader, glsl);
            glCompileShader(shader);
            if (glGetShaderi(shader, GL_COMPILE_STATUS) == GL_FALSE) throw new IllegalStateException(glGetShaderInfoLog(shader));
            glAttachShader(program, shader);
            glLinkProgram(program);
            if (glGetProgrami(program, GL_LINK_STATUS) == GL_FALSE) throw new IllegalStateException(glGetProgramInfoLog(program));
            glUseProgram(program);

            float[] state = new float[count * 4];
            state[center * 4] = 1;
            if (cache != null) for (float value : state) cache.putFloat(value);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, src);
            glBufferData(GL_SHADER_STORAGE_BUFFER, state, GL_DYNAMIC_COPY);
            glBindBuffer(GL_SHADER_STORAGE_BUFFER, dst);
            glBufferData(GL_SHADER_STORAGE_BUFFER, (long) count * 16, GL_DYNAMIC_COPY);
            glBindBuffer(GL_UNIFORM_BUFFER, uniform);
            glBufferData(GL_UNIFORM_BUFFER, 16L, GL_DYNAMIC_DRAW);
            glBindBufferBase(GL_UNIFORM_BUFFER, 0, uniform);
            for (int frame = 0; frame < frames; frame++) {
                glBufferSubData(GL_UNIFORM_BUFFER, 0, new float[]{frame / 60f, 1f / 60f / steps, 0f, 0f});
                for (int i = 0; i < steps; i++) {
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 1, src);
                    glBindBufferBase(GL_SHADER_STORAGE_BUFFER, 2, dst);
                    glDispatchCompute((count + 63) / 64, 1, 1);
                    glMemoryBarrier(GL_SHADER_STORAGE_BARRIER_BIT | GL_BUFFER_UPDATE_BARRIER_BIT);
                    int swap = src;
                    src = dst;
                    dst = swap;
                }
                // Offline opt-in readback. The original fast path still reads only the last frame.
                if (cache != null || frame == frames - 1) {
                    glBindBuffer(GL_SHADER_STORAGE_BUFFER, src);
                    glGetBufferSubData(GL_SHADER_STORAGE_BUFFER, 0, state);
                    if (cache != null) for (float value : state) {
                        if (!Float.isFinite(value)) throw new IllegalStateException("Invalid state after frame " + (frame + 1));
                        cache.putFloat(value);
                    }
                }
            }
            int error = glGetError();
            if (error != GL_NO_ERROR) throw new IllegalStateException("OpenGL error " + error);
            return state;
        } finally {
            glUseProgram(0);
            glDeleteBuffers(src);
            glDeleteBuffers(dst);
            glDeleteBuffers(uniform);
            glDeleteShader(shader);
            glDeleteProgram(program);
        }
    }
}
