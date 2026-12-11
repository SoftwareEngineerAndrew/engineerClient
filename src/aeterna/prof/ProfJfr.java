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
   /**
    * The sampling knobs of one recording (Tunables.profJfr*, guessed starting points), read once at start: the recording and its
    * summary use the same values even when a setting changes mid-session, and the summary "config" says which ones they were.
    */
   static final class Config {
      final int executionMs = io.github.aeterna.Tunables.profJfrExecutionMs;
      final int allocPerSec = io.github.aeterna.Tunables.profJfrAllocPerSec;
      final int lockMs = io.github.aeterna.Tunables.profJfrLockMs;
      final int parkMs = io.github.aeterna.Tunables.profJfrParkMs;
      final int compileMs = io.github.aeterna.Tunables.profJfrCompileMs;
      final int vmOpMs = io.github.aeterna.Tunables.profJfrVmOpMs;
      final int nativeMs = io.github.aeterna.Tunables.profJfrNativeMs;
      final int safepointMs = io.github.aeterna.Tunables.profJfrSafepointMs;
      final int threadStatsMs = io.github.aeterna.Tunables.profJfrThreadStatsMs;
      final int top = Math.max(1, io.github.aeterna.Tunables.profJfrTop);
      final int stackDepth = Math.max(1, io.github.aeterna.Tunables.profJfrStackDepth);
   }

   private static @Nullable Object recording;
   private static @Nullable Config config;
   private static @Nullable String unavailableReason;
   private static String renderThreadName = "Render thread";

   private ProfJfr() {
   }

   static void start() {
      unavailableReason = null;
      renderThreadName = Thread.currentThread().getName();
      if (!io.github.aeterna.Tunables.profJfr) {
         recording = null;
         unavailableReason = "off (Render Engine > Tuning > Prof JFR)";
         return;
      }
      Config c = new Config();
      try {
         jdk.jfr.Recording r = new jdk.jfr.Recording();
         r.setName("aeterna-prof");
         r.enable("jdk.ObjectAllocationSample").withStackTrace().with("throttle", c.allocPerSec + "/s");
         r.enable("jdk.ExecutionSample").withPeriod(Duration.ofMillis(c.executionMs));
         r.enable("jdk.GarbageCollection");
         r.enable("jdk.GCPhasePause");
         r.enable("jdk.JavaMonitorEnter").withThreshold(Duration.ofMillis(c.lockMs)).withStackTrace();
         r.enable("jdk.ThreadPark").withThreshold(Duration.ofMillis(c.parkMs)).withStackTrace();
         r.enable("jdk.Compilation").withThreshold(Duration.ofMillis(c.compileMs));
         r.enable("jdk.ExecuteVMOperation").withThreshold(Duration.ofMillis(c.vmOpMs));
         // render-thread time inside native code (Vulkan driver, SDL) that ExecutionSample cannot see
         r.enable("jdk.NativeMethodSample").withPeriod(Duration.ofMillis(c.nativeMs));
         // ZGC allocation stalls: the GC hitch that pause counts miss (a thread waits for memory, no pause is logged)
         r.enable("jdk.ZAllocationStall").withThreshold(Duration.ZERO).withStackTrace();
         r.enable("jdk.SafepointBegin").withThreshold(Duration.ofMillis(c.safepointMs));
         r.enable("jdk.Deoptimization").withThreshold(Duration.ZERO);
         r.enable("jdk.ThreadAllocationStatistics").withPeriod(Duration.ofMillis(c.threadStatsMs));
         // N04: every class the render thread loads mid-session, with who triggered it (the preload list is derived from these)
         r.enable("jdk.ClassLoad").withThreshold(Duration.ZERO).withStackTrace();
         r.setToDisk(true);
         r.start();
         recording = r;
         config = c;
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
      Config c = config;
      recording = null;
      config = null;
      if (rec == null || c == null) {
         return "{\"available\": false, \"reason\": \"" + esc(unavailableReason == null ? "not started" : unavailableReason) + "\"}";
      }
      net.minecraft.util.Util.ioPool().execute(() -> {
         try {
            finishRecording(rec, c, jfrPath, summaryPath, durationSec);
            Aeterna.LOG.info("[AeternaProf/JFR] wrote {} and {}", jfrPath.getFileName(), summaryPath.getFileName());
            onDone.run();
         } catch (Throwable t) {
            Aeterna.LOG.warn("[AeternaProf/JFR] dump/summary failed: {}", t.toString());
         }
      });
      return "{\"available\": true, \"file\": \"" + esc(jfrPath.getFileName().toString()) + "\", \"summaryFile\": \""
         + esc(summaryPath.getFileName().toString()) + "\"}";
   }

   /** stopAsync's work on the calling thread (ProfJfrTest runs the whole record -> dump -> summary path headless). */
   static boolean stopSync(Path jfrPath, Path summaryPath, double durationSec) throws Exception {
      Object rec = recording;
      Config c = config;
      recording = null;
      config = null;
      if (rec == null || c == null) {
         return false;
      }
      finishRecording(rec, c, jfrPath, summaryPath, durationSec);
      return true;
   }

   private static void finishRecording(Object rec, Config c, Path jfrPath, Path summaryPath, double durationSec) throws Exception {
      jdk.jfr.Recording r = (jdk.jfr.Recording)rec;
      r.stop();
      r.dump(jfrPath);
      r.close();
      Files.writeString(summaryPath, summarize(jfrPath, durationSec, c), StandardCharsets.UTF_8);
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

   private static String summarize(Path jfrPath, double durationSec, Config c) throws Exception {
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
      Map<String, Counter> nativeSelf = new HashMap<>();
      Map<String, Counter> nativeApp = new HashMap<>();
      Map<String, Counter> nativeByThread = new HashMap<>();
      Map<String, Counter> stalls = new HashMap<>();
      Map<String, Counter> stallThreads = new HashMap<>();
      Map<String, Counter> deopts = new HashMap<>();
      // thread id -> {first allocated, last allocated}; ThreadAllocationStatistics carries running totals
      Map<Long, long[]> threadAlloc = new HashMap<>();
      Map<Long, String> threadAllocName = new HashMap<>();
      List<String> safepointEvents = new ArrayList<>();
      // N04: render-thread class loads, all of them (tSec, ms, class, loader, trigger); other threads only counted
      List<String> classLoads = new ArrayList<>();
      long classLoadRenderNs = 0L;
      long classLoadOther = 0L;
      long renderNativeSamples = 0L;
      long stallCount = 0L;
      long stallTotalNs = 0L;
      long stallMaxNs = 0L;
      long safepointCount = 0L;
      long safepointTotalNs = 0L;
      long safepointMaxNs = 0L;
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
                     allocSites.computeIfAbsent(cls + " @ " + appKey(e.getStackTrace(), c.stackDepth), k -> new Counter()).add(w);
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
                     locks.computeIfAbsent(mon + " @ " + appKey(e.getStackTrace(), c.stackDepth), k -> new Counter())
                        .add(e.getDuration().toNanos());
                  }
               }
               case "jdk.ThreadPark" -> {
                  if (isRender(e.getThread("eventThread"))) {
                     parks.computeIfAbsent(appKey(e.getStackTrace(), c.stackDepth + 1), k -> new Counter()).add(e.getDuration().toNanos());
                  }
               }
               case "jdk.Compilation" -> {
                  String m = e.getValue("method") instanceof jdk.jfr.consumer.RecordedMethod rm ? rm.getType().getName() + "." + rm.getName() : "?";
                  compiles.computeIfAbsent(m, k -> new Counter()).add(e.getDuration().toNanos());
               }
               case "jdk.NativeMethodSample" -> {
                  jdk.jfr.consumer.RecordedThread t = e.getThread("sampledThread");
                  nativeByThread.computeIfAbsent(threadName(t), k -> new Counter()).add(1L);
                  if (!isRender(t)) {
                     continue;
                  }
                  renderNativeSamples++;
                  jdk.jfr.consumer.RecordedStackTrace st = e.getStackTrace();
                  if (st == null || st.getFrames().isEmpty()) {
                     continue;
                  }
                  nativeSelf.computeIfAbsent(frameKey(st.getFrames().get(0)), k -> new Counter()).add(1L);
                  nativeApp.computeIfAbsent(appKey(st, c.stackDepth), k -> new Counter()).add(1L);
               }
               case "jdk.ZAllocationStall" -> {
                  long d = e.getDuration().toNanos();
                  stallCount++;
                  stallTotalNs += d;
                  if (d > stallMaxNs) {
                     stallMaxNs = d;
                  }
                  stallThreads.computeIfAbsent(threadName(e.getThread("eventThread")), k -> new Counter()).add(d);
                  stalls.computeIfAbsent(appKey(e.getStackTrace(), c.stackDepth), k -> new Counter()).add(d);
               }
               case "jdk.SafepointBegin" -> {
                  long d = e.getDuration().toNanos();
                  safepointCount++;
                  safepointTotalNs += d;
                  if (d > safepointMaxNs) {
                     safepointMaxNs = d;
                  }
                  if (safepointEvents.size() < 60) {
                     safepointEvents.add(String.format(Locale.ROOT, "{\"tSec\": %.2f, \"ms\": %.3f}", (e.getStartTime().toEpochMilli() - firstTs) / 1000.0,
                        d / 1e6));
                  }
               }
               case "jdk.Deoptimization" -> {
                  String m = e.getValue("method") instanceof jdk.jfr.consumer.RecordedMethod rm ? rm.getType().getName() + "." + rm.getName() : "?";
                  String reason = safeString(e, "reason");
                  deopts.computeIfAbsent(m + " (" + reason + ")", k -> new Counter()).add(1L);
               }
               case "jdk.ThreadAllocationStatistics" -> {
                  jdk.jfr.consumer.RecordedThread t = e.getThread("thread");
                  if (t != null) {
                     long allocated = e.getLong("allocated");
                     long[] fl = threadAlloc.computeIfAbsent(t.getJavaThreadId(), k -> new long[]{allocated, allocated});
                     fl[1] = allocated;
                     threadAllocName.putIfAbsent(t.getJavaThreadId(), threadName(t));
                  }
               }
               case "jdk.ClassLoad" -> {
                  if (!isRender(e.getThread("eventThread"))) {
                     classLoadOther++;
                     continue;
                  }
                  long d = e.getDuration().toNanos();
                  classLoadRenderNs += d;
                  jdk.jfr.consumer.RecordedClass lc = e.getClass("loadedClass");
                  jdk.jfr.consumer.RecordedClassLoader cl = e.getValue("definingClassLoader");
                  classLoads.add(String.format(Locale.ROOT, "{\"tSec\": %.3f, \"ms\": %.3f, \"class\": \"%s\", \"loader\": \"%s\", \"trigger\": \"%s\"}",
                     (e.getStartTime().toEpochMilli() - firstTs) / 1000.0, d / 1e6, esc(lc == null ? "?" : lc.getName()),
                     esc(cl == null || cl.getType() == null ? "bootstrap" : cl.getType().getName()), esc(appKey(e.getStackTrace(), c.stackDepth))));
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
      sb.append("{\n  \"schemaVersion\": 2,\n");
      sb.append(String.format(
         Locale.ROOT,
         "  \"config\": {\"executionPeriodMs\": %d, \"allocationThrottle\": \"%d/s\", \"lockThresholdMs\": %d, \"parkThresholdMs\": %d, \"compileThresholdMs\": %d, \"vmOpThresholdMs\": %d, \"nativePeriodMs\": %d, \"safepointMinMs\": %d, \"threadStatsPeriodMs\": %d, \"top\": %d, \"stackKeyDepth\": %d, \"renderThread\": \"%s\", \"durationSec\": %.2f},\n",
         c.executionMs, c.allocPerSec, c.lockMs, c.parkMs, c.compileMs, c.vmOpMs, c.nativeMs, c.safepointMs, c.threadStatsMs, c.top, c.stackDepth,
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
      appendTop(sb, c.top, "renderAllocSites", allocSites, "bytes", durationSec, true);
      appendTop(sb, c.top, "renderAllocClasses", allocClasses, "bytes", durationSec, true);
      appendTop(sb, c.top, "otherThreadAllocs", allocOtherThreads, "bytes", durationSec, true);
      appendTop(sb, c.top, "renderCpuSelf", cpuSelf, "samples", durationSec, true);
      appendTop(sb, c.top, "renderCpuInclusive", cpuInclusive, "samples", durationSec, true);
      appendTop(sb, c.top, "renderCpuFirstModFrame", cpuModFrames, "samples", durationSec, true);
      appendTop(sb, c.top, "cpuByThread", cpuByThread, "samples", durationSec, true);
      appendTop(sb, c.top, "renderLockWaits", locks, "ns", durationSec, true);
      appendTop(sb, c.top, "renderParks", parks, "ns", durationSec, true);
      appendTop(sb, c.top, "slowCompiles", compiles, "ns", durationSec, true);
      appendTop(sb, c.top, "vmOperations", vmOps, "ns", durationSec, true);
      Map<String, Counter> threadAllocs = new HashMap<>();
      for (Map.Entry<Long, long[]> en : threadAlloc.entrySet()) {
         long d = en.getValue()[1] - en.getValue()[0];
         if (d > 0L) {
            threadAllocs.computeIfAbsent(threadAllocName.getOrDefault(en.getKey(), "?"), k -> new Counter()).add(d);
         }
      }
      sb.append(String.format(Locale.ROOT, "  \"renderNative\": {\"samples\": %d, \"periodMs\": %d},\n", renderNativeSamples,
         io.github.aeterna.Tunables.profJfrNativeMs));
      appendTop(sb, c.top, "renderNativeSelf", nativeSelf, "samples", durationSec, true);
      appendTop(sb, c.top, "renderNativeApp", nativeApp, "samples", durationSec, true);
      appendTop(sb, c.top, "nativeByThread", nativeByThread, "samples", durationSec, true);
      sb.append(String.format(Locale.ROOT, "  \"allocationStalls\": {\"count\": %d, \"totalMs\": %.3f, \"maxMs\": %.3f},\n", stallCount, stallTotalNs / 1e6,
         stallMaxNs / 1e6));
      appendTop(sb, c.top, "allocationStallThreads", stallThreads, "ns", durationSec, true);
      appendTop(sb, c.top, "allocationStallSites", stalls, "ns", durationSec, true);
      sb.append(String.format(Locale.ROOT, "  \"safepointSync\": {\"what\": \"time for every thread to reach a safepoint (the operation itself is in vmOperations)\", \"count\": %d, \"totalMs\": %.3f, \"maxMs\": %.3f, \"minRecordedMs\": %d, \"events\": [%s]},\n",
         safepointCount, safepointTotalNs / 1e6, safepointMaxNs / 1e6, io.github.aeterna.Tunables.profJfrSafepointMs, String.join(", ", safepointEvents)));
      appendTop(sb, c.top, "deoptimizations", deopts, "deopts", durationSec, true);
      sb.append(String.format(Locale.ROOT, "  \"renderClassLoads\": {\"what\": \"every class first loaded on the render thread during the session (N04 preload source)\", \"count\": %d, \"totalMs\": %.3f, \"otherThreads\": %d, \"events\": [%s]},\n",
         classLoads.size(), classLoadRenderNs / 1e6, classLoadOther, String.join(", ", classLoads)));
      appendTop(sb, c.top, "threadAllocations", threadAllocs, "bytes", durationSec, false);
      sb.append("}\n");
      return sb.toString();
   }

   private static void appendTop(StringBuilder sb, int top, String name, Map<String, Counter> map, String unit, double durationSec, boolean comma) {
      List<Map.Entry<String, Counter>> list = new ArrayList<>(map.entrySet());
      list.sort((a, b) -> Long.compare(b.getValue().weight, a.getValue().weight));
      long total = 0L;
      for (Map.Entry<String, Counter> en : list) {
         total += en.getValue().weight;
      }
      sb.append("  \"").append(name).append("\": {\"unit\": \"").append(unit).append("\", \"total\": ").append(total).append(", \"top\": [");
      for (int i = 0, n = Math.min(top, list.size()); i < n; i++) {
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

   // First `depth` frames (Tunables.profJfrStackDepth) starting at the first non-JDK frame: the code that actually asked for the work.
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

   private static String safeString(jdk.jfr.consumer.RecordedEvent e, String field) {
      try {
         String v = e.getString(field);
         return v == null ? "?" : v;
      } catch (Throwable t) {
         return "?";
      }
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
