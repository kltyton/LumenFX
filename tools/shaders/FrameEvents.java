import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

/** Join a local JFR to monotonic frame boundaries. Overlap is evidence of timing, not causality. */
public final class FrameEvents {
    record Anchor(long mono, Instant utc, long thread) {
        long map(Instant time) { return mono + Duration.between(utc, time).toNanos(); }
    }
    record Gap(int number, long start, long end) {}

    private static Anchor anchor(Path file, String scene, String edge) throws IOException {
        Anchor value = null;
        try (RecordingFile reader = new RecordingFile(file)) {
            while (reader.hasMoreEvents()) {
                var event = reader.readEvent();
                if (!event.getEventType().getName().equals("lfx.FrameAnchor")
                        || !event.getString("name").equals(scene + "/" + edge)) continue;
                if (value != null) throw new IllegalArgumentException("Ambiguous scene anchor");
                value = new Anchor(event.getLong("nanos"), event.getStartTime(), event.getThread().getJavaThreadId());
            }
        }
        if (value == null) throw new IllegalArgumentException("Missing scene anchor " + scene + "/" + edge);
        return value;
    }

    private static String stack(RecordedEvent event) {
        if (event.getStackTrace() == null) return "";
        var path = new ArrayList<String>();
        for (var f : event.getStackTrace().getFrames()) {
            if (f.getMethod() == null) continue;
            path.add(f.getMethod().getType().getName() + "." + f.getMethod().getName());
            if (path.size() == 12) break;
        }
        return String.join(" > ", path);
    }

    public static void main(String[] args) throws IOException {
        if (args.length != 4) throw new IllegalArgumentException("recording.jfr scene-id frames.cpu.tsv min-ms");
        Path file = Path.of(args[0]);
        Anchor first = anchor(file, args[1], "start"), last = anchor(file, args[1], "end");
        long drift = first.map(last.utc) - last.mono;
        if (first.thread != last.thread || last.mono <= first.mono || Math.abs(drift) > 1_000_000)
            throw new IllegalArgumentException("Inconsistent thread or clocks, drift ns " + drift);
        long threshold = Math.round(Double.parseDouble(args[3]) * 1e6);
        if (threshold <= 0) throw new IllegalArgumentException("Invalid threshold");
        List<Gap> gaps = new ArrayList<>();
        int frame = 0;
        long previous = -1;
        for (var line : Files.readAllLines(Path.of(args[2]))) {
            if (line.startsWith("start_ns\t")) continue;
            String[] row = line.split("\t");
            long start = Long.parseLong(row[0]), duration = Long.parseLong(row[1]);
            long end = Math.addExact(start, duration);
            if (start < first.mono || end > last.mono || duration <= 0 || frame > 0 && start != previous)
                throw new IllegalArgumentException("Frame timeline disagrees with recording");
            frame++;
            previous = end;
            if (duration >= threshold) gaps.add(new Gap(frame, start, end));
        }
        if (frame == 0) throw new IllegalArgumentException("No frame boundaries");
        System.err.printf("%s frames=%d gaps=%d anchorDriftNs=%d%n", args[1], frame, gaps.size(), drift);
        System.out.println("frame\tkind\toffset_ns\toverlap_ns\tstack");
        if (gaps.isEmpty()) return;
        try (RecordingFile reader = new RecordingFile(file)) {
            while (reader.hasMoreEvents()) {
                var event = reader.readEvent();
                String kind = event.getEventType().getName();
                boolean sample = kind.equals("jdk.ExecutionSample") || kind.equals("jdk.NativeMethodSample");
                if (!kind.equals("jdk.GCPhasePause") && !kind.equals("jdk.SafepointBegin")) {
                    if (!sample && !kind.equals("jdk.JavaMonitorEnter") && !kind.equals("jdk.JavaMonitorWait")
                            && !kind.equals("jdk.ThreadPark") && !kind.equals("jdk.ThreadSleep")
                            && !kind.equals("jdk.FileRead") && !kind.equals("jdk.FileWrite")) continue;
                    RecordedThread thread = sample ? event.getThread("sampledThread") : event.getThread();
                    if (thread == null || thread.getJavaThreadId() != first.thread) continue;
                }
                long point = first.map(event.getStartTime()), stop = first.map(event.getEndTime());
                if (point >= last.mono || stop < first.mono) continue;
                for (Gap gap : gaps) {
                    if (gap.start > stop) break;
                    if (point >= gap.end || stop <= gap.start && point < gap.start) continue;
                    long overlap = Math.min(gap.end, stop) - Math.max(gap.start, point);
                    System.out.printf("%d\t%s\t%d\t%d\t%s%n", gap.number, kind,
                            point - gap.start, overlap, stack(event));
                }
            }
        }
    }
}
