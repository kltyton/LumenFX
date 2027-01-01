import java.util.ArrayList;
import org.lwjgl.opengl.GL;

import static org.lwjgl.glfw.GLFW.*;
import static org.lwjgl.opengl.GL33C.*;

/** Offline GL queue and overflow probe. Never opens a visible window. */
public final class GpuIntervalsProbe {
    private static void require(boolean value) {
        if (!value) throw new AssertionError("GL timing invariant");
    }

    public static void main(String[] args) {
        require(glfwInit());
        glfwWindowHint(GLFW_VISIBLE, GLFW_FALSE);
        glfwWindowHint(GLFW_FOCUSED, GLFW_FALSE);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MAJOR, 3);
        glfwWindowHint(GLFW_CONTEXT_VERSION_MINOR, 3);
        glfwWindowHint(GLFW_OPENGL_PROFILE, GLFW_OPENGL_CORE_PROFILE);
        long handle = glfwCreateWindow(64, 64, "timing", 0L, 0L);
        try {
            require(handle != 0);
            glfwMakeContextCurrent(handle);
            GL.createCapabilities();
            var ready = new ArrayList<GpuIntervals.Range>();
            try (var ring = new GpuIntervals(3)) {
                for (int batch = 0; batch < 4; batch++) {
                    for (int i = 1; i <= 4; i++) {
                        int sequence = batch * 4 + i;
                        boolean recording = ring.begin(sequence);
                        require(recording == (i < 4));
                        glClearColor(sequence / 16f, .5f, 0, 1);
                        glClear(GL_COLOR_BUFFER_BIT);
                        if (recording) ring.end();
                    }
                    require(ring.pending() == 3 && ring.dropped() == batch + 1);
                    glFlush();
                    long deadline = System.nanoTime() + 2_000_000_000L;
                    while (ring.pending() > 0 && System.nanoTime() < deadline) {
                        require(ring.poll(1, ready::add) <= 1);
                        Thread.onSpinWait();
                    }
                    require(ring.pending() == 0 && ring.invalid() == 0);
                }
                require(ready.size() == 12);
                System.out.println(GpuIntervals.HEADER);
                for (int i = 0; i < ready.size(); i++) {
                    var r = ready.get(i);
                    require(r.sequence() == i + 1 + i / 3 && r.begin() <= r.end() && r.elapsed() >= 0);
                    System.out.println(r.row());
                }
                require(ready.stream().anyMatch(r -> r.elapsed() > 0));
                require(ring.begin(17));
                ring.end(); // close with a pending pair
            }
            require(glGetError() == GL_NO_ERROR);
            System.err.println("PASS " + glGetString(GL_RENDERER) + " ready=12 skipped=4");
        } finally {
            if (handle != 0L) glfwDestroyWindow(handle);
            glfwTerminate();
        }
    }
}
