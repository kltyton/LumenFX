// SPDX-License-Identifier: GPL-3.0-or-later
package example;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.zip.ZipFile;
import javax.imageio.ImageIO;
import org.lwjgl.glfw.GLFW;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GL45C;
import org.lwjgl.system.MemoryStack;

/** Renders the actual packed texture set through the generated fragment shader on a small offscreen target. */
public final class BlenderSurfaceCheck {
    private static final String VERTEX = """
            #version 330
            out vec2 effectUV;
            out vec4 effectColor;
            out vec3 effectPosition;
            out vec3 effectNormal;
            out vec4 effectTangent;
            void main() {
                vec2 corner = vec2((gl_VertexID << 1) & 2, gl_VertexID & 2);
                gl_Position = vec4(corner * 2.0 - 1.0, 0.0, 1.0);
                effectUV = corner;
                effectColor = vec4(1);
                effectPosition = vec3(0,0,-3);
                effectNormal = vec3(0,1,0);
                effectTangent = vec4(1,0,0,1);
            }
            """;

    private static int shader(int stage, String text) {
        int shader = GL45C.glCreateShader(stage);
        GL45C.glShaderSource(shader, text);
        GL45C.glCompileShader(shader);
        if (GL45C.glGetShaderi(shader, GL45C.GL_COMPILE_STATUS) == 0)
            throw new AssertionError(GL45C.glGetShaderInfoLog(shader));
        return shader;
    }

    private static String text(ZipFile zip, String path) throws Exception {
        try (var in = zip.getInputStream(zip.getEntry(path))) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    private static float draw(ZipFile zip, JsonObject mat, int program, int ubo) throws Exception {
        int index = 0;
        int[] textures = new int[4];
        for (var entry : mat.getAsJsonObject("textures").entrySet()) {
            int location = GL45C.glGetUniformLocation(program, entry.getKey());
            if (location < 0) throw new AssertionError("Inactive map " + entry.getKey());
            GL45C.glUniform1i(location, index);
            GL45C.glActiveTexture(GL45C.GL_TEXTURE0 + index);
            GL45C.glBindTexture(GL45C.GL_TEXTURE_2D, textures[index++] = GL45C.glGenTextures());
            String path = "assets/" + entry.getValue().getAsString().replace(':', '/');
            try (var in = zip.getInputStream(zip.getEntry(path))) {
                var image = ImageIO.read(in);
                int width = image.getWidth(), height = image.getHeight();
                var pixels = ByteBuffer.allocateDirect(width * height * 4);
                for (int y = 0; y < height; y++) for (int x = 0; x < width; x++) {
                    int p = image.getRGB(x, y);
                    pixels.put((byte)(p >> 16)).put((byte)(p >> 8)).put((byte)p).put((byte)(p >> 24));
                }
                GL45C.glTexImage2D(GL45C.GL_TEXTURE_2D, 0, GL45C.GL_RGBA8, width, height, 0,
                        GL45C.GL_RGBA, GL45C.GL_UNSIGNED_BYTE, pixels.flip());
                GL45C.glTexParameteri(GL45C.GL_TEXTURE_2D, GL45C.GL_TEXTURE_MIN_FILTER, GL45C.GL_LINEAR);
            }
        }
        float[] params = new float[8];
        for (int i = 0; i < 4; i++) params[i+4] = mat.getAsJsonArray("parameters").get(i).getAsFloat();
        GL45C.glNamedBufferData(ubo, params, GL45C.GL_DYNAMIC_DRAW);
        GL45C.glDrawArrays(GL45C.GL_TRIANGLES, 0, 3);
        GL45C.glDeleteTextures(textures);
        try (var stack = MemoryStack.stackPush()) {
            var pixels = stack.mallocFloat(16 * 16 * 4);
            GL45C.glReadPixels(0, 0, 16, 16, GL45C.GL_RGBA, GL45C.GL_FLOAT, pixels);
            float green = 0;
            for (int i = 1; i < pixels.limit(); i += 4) green += pixels.get(i);
            return green / 256;
        }
    }

    public static void main(String[] args) throws Exception {
        if (!GLFW.glfwInit()) throw new AssertionError("GLFW");
        GLFW.glfwWindowHint(GLFW.GLFW_VISIBLE, GLFW.GLFW_FALSE);
        long window = GLFW.glfwCreateWindow(16, 16, "Surface checks", 0, 0);
        if (window == 0) throw new AssertionError("Context");
        try (var zip = new ZipFile(Path.of(args[0]).toFile())) {
            GLFW.glfwMakeContextCurrent(window);
            GL.createCapabilities();
            var effect = JsonParser.parseString(text(zip, "assets/qa/lumenfx/effects/studio.json")).getAsJsonObject();
            int program = GL45C.glCreateProgram();
            GL45C.glAttachShader(program, shader(GL45C.GL_VERTEX_SHADER, VERTEX));
            GL45C.glAttachShader(program, shader(GL45C.GL_FRAGMENT_SHADER,
                    text(zip, "assets/qa/shaders/core/blender/studio/studio.fsh")));
            GL45C.glLinkProgram(program);
            if (GL45C.glGetProgrami(program, GL45C.GL_LINK_STATUS) == 0)
                throw new AssertionError(GL45C.glGetProgramInfoLog(program));
            GL45C.glUseProgram(program);
            GL45C.glBindVertexArray(GL45C.glGenVertexArrays());
            int ubo = GL45C.glCreateBuffers();
            GL45C.glBindBufferBase(GL45C.GL_UNIFORM_BUFFER, 0, ubo);
            int color = GL45C.glCreateTextures(GL45C.GL_TEXTURE_2D);
            GL45C.glTextureStorage2D(color, 1, GL45C.GL_RGBA16F, 16, 16);
            int fb = GL45C.glCreateFramebuffers();
            GL45C.glNamedFramebufferTexture(fb, GL45C.GL_COLOR_ATTACHMENT0, color, 0);
            GL45C.glBindFramebuffer(GL45C.GL_FRAMEBUFFER, fb);
            GL45C.glViewport(0, 0, 16, 16);
            GL45C.glClear(GL45C.GL_COLOR_BUFFER_BIT);
            float[] output = new float[2];
            for (int i = 0; i < 2; i++) {
                var emitter = effect.getAsJsonArray("emitters").get(i).getAsJsonObject();
                var material = effect.getAsJsonObject("materials").getAsJsonObject(emitter.get("material").getAsString());
                output[i] = draw(zip, material, program, ubo);
            }
            if (!(output[0] > 0 && output[1] > output[0] + .1f) || GL45C.glGetError() != 0)
                throw new AssertionError("Bad emission " + output[0] + " -> " + output[1]);
            System.out.println("PASS " + GL45C.glGetString(GL45C.GL_RENDERER)
                    + " actual shader and 4 maps, frame green " + output[0] + " -> " + output[1]);
        } finally {
            GLFW.glfwDestroyWindow(window);
            GLFW.glfwTerminate();
        }
    }
}
