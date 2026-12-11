import jdk.jfr.consumer.*;
import java.nio.file.*;
import java.util.*;
import java.io.*;

/** Collapses JFR stack samples of one thread into weight \t secondSinceStart \t root;...;leaf lines.
 *  Usage: java JfrAgg.java <file.jfr> <out.tsv> <cpu|alloc|native> [thread=Render thread | *]
 *  cpu = jdk.ExecutionSample (weight 1 per sample), alloc = jdk.ObjectAllocationSample (weight = sampled bytes, leaf
 *  frame "<alloc Class>"), native = jdk.NativeMethodSample (only present if the recording enabled it).
 *  secondSinceStart counts from the session start: the optional 5th argument (epoch ms; summary meta.sessionStartEpochMs,
 *  the instant window 't' counts from). Without it, from the first event of the sampled TYPE (approximate; the earliest event
 *  of ANY type could be minutes before the session and left whole dumps unmapped). The base used is printed.
 *  Truncated stacks (JFR depth limit) get a "[TRUNC]" root frame; thread "*" makes the thread name the root frame.
 *  Normally run through tools/prof/jfr2tsv.py, which caches the TSV and checks it against the jfr-summary. */
public class JfrAgg {
  public static void main(String[] a) throws Exception {
    boolean help = a.length > 0 && (a[0].equals("-h") || a[0].equals("--help"));
    if (help || a.length < 3) {
      System.out.println("usage: java JfrAgg.java <file.jfr> <out.tsv> <cpu|alloc|native> [thread (default 'Render thread'; '*' = all threads)]");
      System.out.println("emits: weight<TAB>secondSinceRecordingStart<TAB>root;...;leaf  (cpu weight = samples, alloc weight = bytes)");
      System.exit(help ? 0 : 2);
    }
    Path jfr = Path.of(a[0]);
    Path out = Path.of(a[1]);
    String mode = a[2];
    String thread = a.length > 3 ? a[3] : "Render thread";
    long sessionStartMs = a.length > 4 ? Long.parseLong(a[4]) : -1L;
    String evName = switch (mode) {
      case "cpu" -> "jdk.ExecutionSample";
      case "alloc" -> "jdk.ObjectAllocationSample";
      case "native" -> "jdk.NativeMethodSample";
      default -> throw new IllegalArgumentException("mode must be cpu|alloc|native, got " + mode);
    };
    long minTs = Long.MAX_VALUE;
    HashMap<String, long[]> agg = new HashMap<>();
    long events = 0, truncated = 0, early = 0;
    String base = "session";
    if (sessionStartMs > 0) {
      minTs = sessionStartMs;
    } else {
      // pass 1 (old dumps): first event of the sampled type
      base = "firstSample-APPROX";
      try (RecordingFile rf = new RecordingFile(jfr)) {
        while (rf.hasMoreEvents()) {
          RecordedEvent e = rf.readEvent();
          if (!e.getEventType().getName().equals(evName)) continue;
          long t = e.getStartTime().toEpochMilli();
          if (t < minTs) minTs = t;
        }
      }
    }
    try (RecordingFile rf = new RecordingFile(jfr)) {
      while (rf.hasMoreEvents()) {
        RecordedEvent e = rf.readEvent();
        if (!e.getEventType().getName().equals(evName)) continue;
        RecordedThread t = mode.equals("alloc") ? e.getThread("eventThread") : e.getThread("sampledThread");
        if (t == null) t = e.getThread();
        String tn = t == null ? "?" : t.getJavaName();
        if (!thread.equals("*") && !thread.equals(tn)) continue;
        RecordedStackTrace st = e.getStackTrace();
        if (st == null) continue;
        events++;
        if (st.isTruncated()) truncated++;
        List<RecordedFrame> fr = st.getFrames();
        StringBuilder sb = new StringBuilder(fr.size() * 40);
        if (st.isTruncated()) sb.append("[TRUNC];");
        for (int i = fr.size() - 1; i >= 0; i--) {
          RecordedFrame f = fr.get(i);
          RecordedMethod m = f.getMethod();
          String cls = m.getType().getName();
          sb.append(cls).append('.').append(m.getName());
          if (i > 0) sb.append(';');
        }
        if (mode.equals("alloc")) {
          String oc = e.getClass("objectClass") == null ? "?" : e.getClass("objectClass").getName();
          sb.append(";<alloc ").append(oc).append('>');
        }
        long sec = Math.floorDiv(e.getStartTime().toEpochMilli() - minTs, 1000L);
        if (sec < 0) { early++; continue; }
        long w = mode.equals("alloc") ? e.getLong("weight") : 1L;
        String key = sec + "\t" + (thread.equals("*") ? tn + ";" : "") + sb;
        agg.computeIfAbsent(key, k -> new long[1])[0] += w;
      }
    }
    try (BufferedWriter bw = Files.newBufferedWriter(out)) {
      for (var en : agg.entrySet()) {
        bw.write(Long.toString(en.getValue()[0])); bw.write('\t'); bw.write(en.getKey()); bw.write('\n');
      }
    }
    System.out.println("events=" + events + " truncated=" + truncated + " uniqueKeys=" + agg.size() + " minTs=" + minTs + " base=" + base + " beforeSession=" + early);
  }
}
