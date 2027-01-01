import com.kltyton.lumenfx.api.client.physics.GpuPhysicsTrace;
import java.io.BufferedWriter;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/** Optional host example. Stop between render submissions, then export on a host-owned IO executor. */
public final class ExportPhysicsTrace {
    private ExportPhysicsTrace() {}

    public static CompletableFuture<Integer> finish(GpuPhysicsTrace.Capture capture, Path file, Executor io) {
        capture.close();
        long last = capture.latest();
        return CompletableFuture.supplyAsync(() -> {
            try (var writer = Files.newBufferedWriter(file, StandardCharsets.UTF_8, StandardOpenOption.CREATE_NEW)) {
                writer.write("sequence\tstartedNanos\trecordingNanos\tworldScanNanos\temitters\trejected\tfirstRejection"
                        + "\treservedSlots\tsolverBudgetUsed\tsolverNodes\tdispatches\tworkgroups\tdrawBatches\tworldScans"
                        + "\tsharedWindows\tboxes\ttruncated\tstagingUploadBytes\tjsonBufferBytes\ttrackedBytes"
                        + "\ttrackedPeak\tbirthScale\n");
                int count = 0;
                for (long seq = Math.max(1, last - capture.capacity() + 1); seq <= last; ++seq) {
                    var row = capture.read(seq);
                    if (row == null) throw new IOException("Capture changed while exporting sample " + seq);
                    write(writer, row);
                    ++count;
                }
                return count;
            } catch (IOException e) {
                throw new UncheckedIOException(e);
            }
        }, io);
    }

    static void write(BufferedWriter out, GpuPhysicsTrace.Sample r) throws IOException {
        String reason = r.firstRejection();
        if (reason == null) reason = "";
        out.write(r.sequence() + "\t" + r.startedNanos() + "\t" + r.recordingNanos() + "\t" + r.worldScanNanos()
                + "\t" + r.emitters() + "\t" + r.rejected() + "\t" + reason.replaceAll("[\\r\\n\\t]", " ")
                + "\t" + r.reservedSlots() + "\t" + r.solverBudgetUsed() + "\t" + r.solverNodes()
                + "\t" + r.dispatches() + "\t" + r.workgroups() + "\t" + r.drawBatches() + "\t" + r.worldScans()
                + "\t" + r.sharedWindows() + "\t" + r.boxes() + "\t" + r.truncated() + "\t" + r.stagingUploadBytes()
                + "\t" + r.jsonBufferBytes() + "\t" + r.trackedBytes() + "\t" + r.trackedPeak() + "\t" + r.birthScale() + "\n");
    }
}
