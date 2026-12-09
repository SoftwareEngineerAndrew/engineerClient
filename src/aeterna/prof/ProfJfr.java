package io.github.aeterna.prof;

import io.github.aeterna.Aeterna;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import org.jspecify.annotations.Nullable;

/**
 * JFR side-recording for a /aeterna prof session: attributes Render-thread allocation and CPU to exact methods, and
 * captures GC / safepoint pauses, lock waits and slow JIT compiles. Parsed off-thread into <base>.jfr-summary.json.
 * All JFR types are referenced only inside this class so a runtime without jdk.jfr just reports "unavailable".
 */
final class ProfJfr {
   // Sampling knobs (guessed starting points; written into the summary "config" so results are interpretable).
   static final long EXECUTION_PERIOD_MS = 1L;
   static final String ALLOCATION_THROTTLE = "3000/s";
   static final long LOCK_THRESHOLD_MS = 1L;
   static final long PARK_THRESHOLD_MS = 2L;
   static final long COMPILE_THRESHOLD_MS = 20L;
   static final long VM_OP_THRESHOLD_MS = 1L;
   private static final int TOP = 40;
   private static final int STACK_KEY_DEPTH = 3;

   private static @Nullable Object recording;
   private static @Nullable String unavailableReason;
   private static String renderThreadName = "Render thread";

   private ProfJfr() {
   }

   static void start() {
      unavailableReason = null;
      renderThreadName = Thread.currentThread().getName();
      try {
         jdk.jfr.Recording r = new jdk.jfr.Recording();
         r.setName("aeterna-prof");
         r.enable("jdk.ObjectAllocationSample").withStackTrace().with("throttle", ALLOCATION_THROTTLE);
         r.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(EXECUTION_PERIOD_MS));
         r.enable("jdk.GarbageCollection");
         r.enable("jdk.GCPhasePause");
         r.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(LOCK_THRESHOLD_MS)).withStackTrace();
         r.enable("jdk.ThreadPark").withThreshold(Duration.ofMillis(PARK_THRESHOLD_MS)).withStackTrace();
         r.enable("jdk.Compilation").withThreshold(Duration.ofMillis(COMPILE_THRESHOLD_MS));
         r.enable("jdk.ExecuteVMOperation").withThreshold(Duration.ofMillis(VM_OP_THRESHOLD_MS));
         r.setToDisk(true);
         r.start();
         recording = r;
      } catch (Throwable t) {
         recording = null;
         unavailableReason = t.toString();
         Aeterna.LOG.warn("[AeternaProf/JFR] recording unavailable: {}", t.toString());
      }
   }

   // Detaches the recording; stop + dump + parse run on the io pool so ending a session never hitches the game.
   // Returns the summary.json "jfr" entry naming the files that will appear.
   static String stopAsync(Path jfrPath, Path summaryPath, double durationSec, Runnable onDone) {
      Object rec = recording;
      recording = null;
      if (rec == null) {
         return "{\"available\": false, \"reason\": \"" + esc(unavailableReason == null ? "not started" : unavailableReason) + "\"}";
      }
      net.minecraft.util.Util.ioPool().execute(() -> {
         try {
            jdk.jfr.Recording r = (jdk.jfr.Recording)rec;
            r.stop();
            r.dump(jfrPath);
            r.close();
            Files.writeString(summaryPath, summarize(jfrPath, durationSec), StandardCharsets.UTF_8);
            Aeterna.LOG.info("[AeternaProf/JFR] wrote {} and {}", jfrPath.getFileName(), summaryPath.getFileName());
            onDone.run();
         } catch (Throwable t) {
            Aeterna.LOG.warn("[AeternaProf/JFR] dump/summary failed: {}", t.toString());
         }
      });
      return "{\"available\": true, \"file\": \"" + esc(jfrPath.getFileName().toString()) + "\", \"summaryFile\": \""
         + esc(summaryPath.getFileName().toString()) + "\"}";
   }

   private static final class Counter {
      long count;
      long weight;
      long maxWeight;

      void add(long w) {
         this.count++;
         this.weight += w;
         if (w > this.maxWeight) {
            this.maxWeight = w;
         }
      }
   }

   private static String summarize(Path jfrPath, double durationSec) throws Exception {
      Map<String, Counter> allocSites = new HashMap<>();
      Map<String, Counter> allocClasses = new HashMap<>();
      Map<String, Counter> allocOtherThreads = new HashMap<>();
      Map<String, Counter> cpuSelf = new HashMap<>();
      Map<String, Counter> cpuInclusive = new HashMap<>();
      Map<String, Counter> cpuModFrames = new HashMap<>();
      Map<String, Counter> cpuByThread = new HashMap<>();
      Map<String, Counter> locks = new HashMap<>();
      Map<String, Counter> parks = new HashMap<>();
      Map<String, Counter> compiles = new HashMap<>();
      Map<String, Counter> vmOps = new HashMap<>();
      List<String> gcPauses = new ArrayList<>();
      long renderSamples = 0L;
      long renderAllocWeight = 0L;
      long gcCount = 0L;
      long gcPauseTotalNs = 0L;
      long gcPauseMaxNs = 0L;
      long firstTs = Long.MIN_VALUE;
      Set<String> seen = new HashSet<>();

      try (jdk.jfr.consumer.RecordingFile file = new jdk.jfr.consumer.RecordingFile(jfrPath)) {
         while (file.hasMoreEvents()) {
            jdk.jfr.consumer.RecordedEvent e = file.readEvent();
            String type = e.getEventType().getName();
            if (firstTs == Long.MIN_VALUE) {
               firstTs = e.getStartTime().toEpochMilli();
            }
            switch (type) {
               case "jdk.ObjectAllocationSample" -> {
                  long w = e.getLong("weight");
                  String cls = e.getClass("objectClass") == null ? "?" : e.getClass("objectClass").getName();
                  if (isRender(e.getThread("eventThread"))) {
                     renderAllocWeight += w;
                     allocSites.computeIfAbsent(cls + " @ " + appKey(e.getStackTrace(), STACK_KEY_DEPTH), k -> new Counter()).add(w);
                     allocClasses.computeIfAbsent(cls, k -> new Counter()).add(w);
                  } else {
                     allocOtherThreads.computeIfAbsent(threadName(e.getThread("eventThread")) + " | " + cls, k -> new Counter()).add(w);
                  }
               }
               case "jdk.ExecutionSample" -> {
                  jdk.jfr.consumer.RecordedThread t = e.getThread("sampledThread");
                  cpuByThread.computeIfAbsent(threadName(t), k -> new Counter()).add(1L);
                  if (!isRender(t)) {
                     continue;
                  }
                  renderSamples++;
                  jdk.jfr.consumer.RecordedStackTrace st = e.getStackTrace();
                  if (st == null || st.getFrames().isEmpty()) {
                     continue;
                  }
                  List<jdk.jfr.consumer.RecordedFrame> frames = st.getFrames();
                  cpuSelf.computeIfAbsent(frameKey(frames.get(0)), k -> new Counter()).add(1L);
                  seen.clear();
                  boolean modCounted = false;
                  for (int i = 0, n = Math.min(frames.size(), 64); i < n; i++) {
                     String key = methodKey(frames.get(i));
                     if (seen.add(key)) {
                        cpuInclusive.computeIfAbsent(key, k -> new Counter()).add(1L);
                     }
                     if (!modCounted && isModFrame(frames.get(i))) {
                        cpuModFrames.computeIfAbsent(key, k -> new Counter()).add(1L);
                        modCounted = true;
                     }
                  }
               }
               case "jdk.GarbageCollection" -> {
                  gcCount++;
                  long pause = durNs(e, "sumOfPauses");
                  long longest = durNs(e, "longestPause");
                  gcPauseTotalNs += pause;
                  if (longest > gcPauseMaxNs) {
                     gcPauseMaxNs = longest;
                  }
                  if (gcPauses.size() < 60) {
                     gcPauses.add(String.format(
                        Locale.ROOT,
                        "{\"tSec\": %.2f, \"name\": \"%s\", \"cause\": \"%s\", \"pauseMs\": %.3f, \"longestPauseMs\": %.3f, \"durationMs\": %.2f}",
                        (e.getStartTime().toEpochMilli() - firstTs) / 1000.0, esc(e.getString("name")), esc(e.getString("cause")),
                        pause / 1e6, longest / 1e6, e.getDuration().toNanos() / 1e6
                     ));
                  }
               }
               case "jdk.JavaMonitorEnter" -> {
                  if (isRender(e.getThread("eventThread"))) {
                     String mon = e.getClass("monitorClass") == null ? "?" : e.getClass("monitorClass").getName();
                     locks.computeIfAbsent(mon + " @ " + appKey(e.getStackTrace(), STACK_KEY_DEPTH), k -> new Counter())
                        .add(e.getDuration().toNanos());
                  }
               }
               case "jdk.ThreadPark" -> {
                  if (isRender(e.getThread("eventThread"))) {
                     parks.computeIfAbsent(appKey(e.getStackTrace(), STACK_KEY_DEPTH + 1), k -> new Counter()).add(e.getDuration().toNanos());
                  }
               }
               case "jdk.Compilation" -> {
                  String m = e.getValue("method") instanceof jdk.jfr.consumer.RecordedMethod rm ? rm.getType().getName() + "." + rm.getName() : "?";
                  compiles.computeIfAbsent(m, k -> new Counter()).add(e.getDuration().toNanos());
               }
               case "jdk.ExecuteVMOperation" -> {
                  // getString, not String.valueOf(getValue(..)): the generic getValue binds to valueOf(char[]) and throws
                  vmOps.computeIfAbsent(e.getString("operation"), k -> new Counter()).add(e.getDuration().toNanos());
               }
               default -> {
               }
            }
         }
      }

      StringBuilder sb = new StringBuilder(64 * 1024);
      sb.append("{\n  \"schemaVersion\": 1,\n");
      sb.append(String.format(
         Locale.ROOT,
         "  \"config\": {\"executionPeriodMs\": %d, \"allocationThrottle\": \"%s\", \"lockThresholdMs\": %d, \"parkThresholdMs\": %d, \"compileThresholdMs\": %d, \"vmOpThresholdMs\": %d, \"renderThread\": \"%s\", \"durationSec\": %.2f},\n",
         EXECUTION_PERIOD_MS, ALLOCATION_THROTTLE, LOCK_THRESHOLD_MS, PARK_THRESHOLD_MS, COMPILE_THRESHOLD_MS, VM_OP_THRESHOLD_MS,
         esc(renderThreadName), durationSec
      ));
      sb.append(String.format(
         Locale.ROOT,
         "  \"renderThread\": {\"cpuSamples\": %d, \"sampledAllocMB\": %.1f, \"sampledAllocMBps\": %.2f},\n",
         renderSamples, renderAllocWeight / 1048576.0, renderAllocWeight / 1048576.0 / Math.max(0.001, durationSec)
      ));
      sb.append(String.format(
         Locale.ROOT, "  \"gc\": {\"count\": %d, \"pauseTotalMs\": %.3f, \"pauseMaxMs\": %.3f, \"events\": [%s]},\n",
         gcCount, gcPauseTotalNs / 1e6, gcPauseMaxNs / 1e6, String.join(", ", gcPauses)
      ));
      appendTop(sb, "renderAllocSites", allocSites, "bytes", durationSec, true);
      appendTop(sb, "renderAllocClasses", allocClasses, "bytes", durationSec, true);
      appendTop(sb, "otherThreadAllocs", allocOtherThreads, "bytes", durationSec, true);
      appendTop(sb, "renderCpuSelf", cpuSelf, "samples", durationSec, true);
      appendTop(sb, "renderCpuInclusive", cpuInclusive, "samples", durationSec, true);
      appendTop(sb, "renderCpuFirstModFrame", cpuModFrames, "samples", durationSec, true);
      appendTop(sb, "cpuByThread", cpuByThread, "samples", durationSec, true);
      appendTop(sb, "renderLockWaits", locks, "ns", durationSec, true);
      appendTop(sb, "renderParks", parks, "ns", durationSec, true);
      appendTop(sb, "slowCompiles", compiles, "ns", durationSec, true);
      appendTop(sb, "vmOperations", vmOps, "ns", durationSec, false);
      sb.append("}\n");
      return sb.toString();
   }

   private static void appendTop(StringBuilder sb, String name, Map<String, Counter> map, String unit, double durationSec, boolean comma) {
      List<Map.Entry<String, Counter>> list = new ArrayList<>(map.entrySet());
      list.sort((a, b) -> Long.compare(b.getValue().weight, a.getValue().weight));
      long total = 0L;
      for (Map.Entry<String, Counter> en : list) {
         total += en.getValue().weight;
      }
      sb.append("  \"").append(name).append("\": {\"unit\": \"").append(unit).append("\", \"total\": ").append(total).append(", \"top\": [");
      for (int i = 0, n = Math.min(TOP, list.size()); i < n; i++) {
         Map.Entry<String, Counter> en = list.get(i);
         Counter c = en.getValue();
         if (i > 0) {
            sb.append(", ");
         }
         sb.append(String.format(
            Locale.ROOT,
            "\n    {\"key\": \"%s\", \"events\": %d, \"%s\": %d, \"pct\": %.2f, \"perSec\": %.1f, \"max\": %d}",
            esc(en.getKey()), c.count, unit, c.weight, total == 0L ? 0.0 : 100.0 * c.weight / total, c.weight / Math.max(0.001, durationSec), c.maxWeight
         ));
      }
      sb.append("]}").append(comma ? ",\n" : "\n");
   }

   private static boolean isRender(jdk.jfr.consumer.@Nullable RecordedThread t) {
      return t != null && renderThreadName.equals(t.getJavaName());
   }

   private static String threadName(jdk.jfr.consumer.@Nullable RecordedThread t) {
      if (t == null) {
         return "?";
      }
      String n = t.getJavaName() != null ? t.getJavaName() : t.getOSName();
      // collapse numbered pool threads ("Worker-Main-12" -> "Worker-Main-#")
      return n == null ? "?" : n.replaceAll("\\d+", "#");
   }

   // First STACK_KEY_DEPTH frames starting at the first non-JDK frame: the code that actually asked for the work.
   private static String appKey(jdk.jfr.consumer.@Nullable RecordedStackTrace st, int depth) {
      if (st == null || st.getFrames().isEmpty()) {
         return "?";
      }
      List<jdk.jfr.consumer.RecordedFrame> frames = st.getFrames();
      int start = 0;
      while (start < frames.size() - 1 && isJdkFrame(frames.get(start))) {
         start++;
      }
      StringBuilder sb = new StringBuilder(160);
      for (int i = start, n = Math.min(frames.size(), start + depth); i < n; i++) {
         if (i > start) {
            sb.append(" < ");
         }
         sb.append(frameKey(frames.get(i)));
      }
      return sb.toString();
   }

   private static boolean isJdkFrame(jdk.jfr.consumer.RecordedFrame f) {
      String t = f.getMethod().getType().getName();
      return t.startsWith("java.") || t.startsWith("jdk.") || t.startsWith("sun.") || t.startsWith("kotlin.jvm.internal.")
         || t.startsWith("com.llamalad7.mixinextras.");
   }

   private static boolean isModFrame(jdk.jfr.consumer.RecordedFrame f) {
      String t = f.getMethod().getType().getName();
      return t.startsWith("io.github.aeterna.") || t.startsWith("com.engineerclient.") || t.startsWith("com.adm.");
   }

   private static String methodKey(jdk.jfr.consumer.RecordedFrame f) {
      String t = f.getMethod().getType().getName();
      return t.substring(t.lastIndexOf('.') + 1) + "." + f.getMethod().getName();
   }

   private static String frameKey(jdk.jfr.consumer.RecordedFrame f) {
      return methodKey(f) + ":" + f.getLineNumber();
   }

   private static long durNs(jdk.jfr.consumer.RecordedEvent e, String field) {
      try {
         Duration d = e.getDuration(field);
         return d == null ? 0L : d.toNanos();
      } catch (Throwable t) {
         return 0L;
      }
   }

   static String esc(@Nullable String s) {
      if (s == null) {
         return "";
      }
      return s.replace("\\", "\\\\").replace("\"", "\\\"").replace("\n", " ");
   }
}
