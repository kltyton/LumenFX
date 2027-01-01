import java.util.function.Consumer;
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;

import static org.lwjgl.opengl.GL33C.*;

/**
 * Development host only. Mark an immediate GL command range on its owning thread.
 * A timestamp interval measures queue progress, including any starvation or preemption.
 * It is not shader occupancy and cannot be subtracted from a host clock.
 */
public final class GpuIntervals implements AutoCloseable {
    public static final String HEADER = "sequence\tbegin_ns\tend_ns\tgpu_ns";
    public record Range(long sequence, long begin, long end, long elapsed) {
        public String row() { return sequence + "\t" + begin + "\t" + end + "\t" + elapsed; }
    }

    private final GLCapabilities context = GL.getCapabilities();
    private final Thread owner = Thread.currentThread();
    private final int[] ids;
    private final long[] sequences, starts, ends;
    private int head, pending;
    private long previous, dropped, invalid;
    private boolean active, closed;

    public GpuIntervals(int capacity) {
        if (capacity < 2 || capacity > 4096) throw new IllegalArgumentException("Expected 2 to 4096 pairs");
        if (!context.OpenGL33 || glGetQueryi(GL_TIMESTAMP, GL_QUERY_COUNTER_BITS) != 64)
            throw new IllegalStateException("Requires OpenGL 3.3 and a 64-bit timestamp counter");
        ids = new int[capacity * 2];
        sequences = new long[capacity];
        starts = new long[capacity];
        ends = new long[capacity];
        glGenQueries(ids);
        for (int id : ids) if (id == 0) {
            glDeleteQueries(ids);
            throw new IllegalStateException("Unable to allocate query ring");
        }
    }

    private void checkOwner() {
        if (closed || owner != Thread.currentThread() || GL.getCapabilities() != context)
            throw new IllegalStateException("Call on the original live GL context");
    }

    /** Never skip submitting work when this returns false. Only the measurement was dropped. */
    public boolean begin(long sequence) {
        checkOwner();
        if (active || sequence <= previous) throw new IllegalStateException("Nested or non-monotonic range");
        previous = sequence;
        if (pending == sequences.length) {
            dropped++;
            return false;
        }
        int slot = (head + pending) % sequences.length;
        sequences[slot] = sequence;
        starts[slot] = System.nanoTime();
        glQueryCounter(ids[2 * slot], GL_TIMESTAMP);
        active = true;
        return true;
    }

    public void end() {
        checkOwner();
        if (!active) throw new IllegalStateException("No active range");
        int slot = (head + pending) % sequences.length;
        glQueryCounter(ids[2 * slot + 1], GL_TIMESTAMP);
        ends[slot] = System.nanoTime();
        pending++;
        active = false;
    }

    /** Drain ready results to a memory buffer. Do not log or write files on the rendering thread. */
    public int poll(int limit, Consumer<Range> sink) {
        checkOwner();
        if (active || limit < 1 || sink == null) throw new IllegalArgumentException("Invalid polling phase or sink");
        int count = 0;
        while (pending != 0 && count < limit) {
            int slot = head;
            int first = ids[2 * slot], last = ids[2 * slot + 1];
            if (glGetQueryObjecti(last, GL_QUERY_RESULT_AVAILABLE) == GL_FALSE
                    || glGetQueryObjecti(first, GL_QUERY_RESULT_AVAILABLE) == GL_FALSE) break;
            long elapsed = glGetQueryObjectui64(last, GL_QUERY_RESULT) - glGetQueryObjectui64(first, GL_QUERY_RESULT);
            head = (head + 1) % sequences.length;
            pending--;
            count++;
            if (elapsed < 0) invalid++;
            else sink.accept(new Range(sequences[slot], starts[slot], ends[slot], elapsed));
        }
        return count;
    }

    public long dropped() { return dropped; }
    public long invalid() { return invalid; }
    public int pending() { return pending; }

    /** Releases queries without forcing the driver to finish trailing submissions. */
    @Override public void close() {
        if (closed) return;
        checkOwner();
        glDeleteQueries(ids);
        closed = true;
    }
}
