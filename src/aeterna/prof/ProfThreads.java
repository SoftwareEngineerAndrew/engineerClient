package io.github.aeterna.prof;

import io.github.aeterna.Aeterna;
import java.lang.management.ManagementFactory;
import java.lang.management.ThreadInfo;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import org.jspecify.annotations.Nullable;

/**
 * Every thread's CPU for a prof session (chunk builders, Polydium's present thread, netty, Sodium workers next to the render
 * thread). At each window flush the render thread asks the session's daemon to read all threads' CPU time in one bulk ThreadMXBean
 * call; threads are grouped by name with digits collapsed ("Worker-Main-#"). The daemon queues a {"type":"threads"} line that the
 * render thread appends to windows.jsonl at its next flush, and writes per-group totals to <base>.threads.json at the end.
 * Each session owns its sampler (daemon, maps, queue), so a session started while the last one is still writing its totals
 * shares nothing with it.
 */
final class ProfThreads {
   private ProfThreads() {}

   // groups listed per window line, the rest summed as "<other>" (line size guard, not a measurement constant)
   static final int TOP_PER_WINDOW = 16;

   // render thread only
   private static @Nullable Sampler current;

   static String group(String name) {
      return name.replaceAll("\\d+", "#");
   }

   static void start() {
      stopNow();
      Sampler s = new Sampler();
      current = s;
      s.exec.execute(() -> s.sampleNow(-1L));
   }

   /** Render thread, at a window flush. */
   static void sample(long tSec) {
      Sampler s = current;
      if (s != null) {
         s.exec.execute(() -> s.sampleNow(tSec));
      }
   }

   /** Render thread: moves finished lines into the windows list (each is one window's sample). */
   static void drainTo(List<String> out, int max) {
      Sampler s = current;
      if (s == null) {
         return;
      }
      String line;
      while (out.size() < max && (line = s.lines.poll()) != null) {
         out.add(line);
      }
   }

   /** Render thread, at file write: the totals file is written after every queued sample. */
   static void finish(Path totalsFile, double durationSec) {
      Sampler s = current;
      current = null;
      if (s == null) {
         return;
      }
      s.exec.execute(() -> s.writeTotals(totalsFile, durationSec));
      s.exec.shutdown();
   }

   static void stopNow() {
      Sampler s = current;
      current = null;
      if (s != null) {
         s.exec.shutdownNow();
      }
   }

   private static final class Sampler {
      final ExecutorService exec = Executors.newSingleThreadExecutor(r -> {
         Thread t = new Thread(r, "Aeterna-Prof-Threads");
         t.setDaemon(true);
         return t;
      });
      final ConcurrentLinkedQueue<String> lines = new ConcurrentLinkedQueue<>();
      // the fields below are touched by this sampler's daemon only
      private final Map<Long, Long> lastCpu = new HashMap<>();
      private final Map<Long, String> groupOf = new HashMap<>();
      private final Map<String, long[]> totals = new HashMap<>();
      private final long startNs = System.nanoTime();
      private long lastSampleNs;
      private boolean primed;
      private @Nullable String unavailable;

      void sampleNow(long tSec) {
         try {
            java.lang.management.ThreadMXBean mx = ManagementFactory.getThreadMXBean();
            if (!(mx instanceof com.sun.management.ThreadMXBean sun) || !mx.isThreadCpuTimeSupported()) {
               unavailable = "thread CPU time unsupported";
               return;
            }
            if (!mx.isThreadCpuTimeEnabled()) {
               mx.setThreadCpuTimeEnabled(true);
            }
            long now = System.nanoTime();
            long[] ids = mx.getAllThreadIds();
            long[] cpu = sun.getThreadCpuTime(ids);
            Map<String, Long> window = new HashMap<>();
            Set<Long> alive = new HashSet<>(ids.length * 2);
            for (int i = 0; i < ids.length; i++) {
               long id = ids[i];
               long c = cpu[i];
               if (c < 0L) {
                  continue;
               }
               alive.add(id);
               String g = groupOf.get(id);
               if (g == null) {
                  ThreadInfo ti = mx.getThreadInfo(id);
                  if (ti == null) {
                     continue;
                  }
                  g = group(ti.getThreadName());
                  groupOf.put(id, g);
               }
               Long prev = lastCpu.put(id, c);
               // a thread first seen after the priming sample was born since the previous sample: all its CPU is new
               long d = prev != null ? c - prev : primed ? c : 0L;
               if (d > 0L) {
                  window.merge(g, d, Long::sum);
                  totals.computeIfAbsent(g, k -> new long[1])[0] += d;
               }
            }
            lastCpu.keySet().retainAll(alive);
            groupOf.keySet().retainAll(alive);
            double wallMs = (now - lastSampleNs) / 1e6;
            lastSampleNs = now;
            if (!primed) {
               primed = true;
               return;
            }
            double proc = -1.0;
            double sys = -1.0;
            if (ManagementFactory.getOperatingSystemMXBean() instanceof com.sun.management.OperatingSystemMXBean os) {
               proc = os.getProcessCpuLoad();
               sys = os.getCpuLoad();
            }
            List<Map.Entry<String, Long>> list = new ArrayList<>(window.entrySet());
            list.sort((a, b) -> Long.compare(b.getValue(), a.getValue()));
            StringBuilder sb = new StringBuilder(1024);
            sb.append(String.format(Locale.ROOT,
               "{\"type\":\"threads\",\"t\":%d,\"wallMs\":%.1f,\"cores\":%d,\"procCpuPct\":%.1f,\"sysCpuPct\":%.1f,\"cpuMs\":{", tSec, wallMs,
               Runtime.getRuntime().availableProcessors(), proc < 0.0 ? -1.0 : proc * 100.0, sys < 0.0 ? -1.0 : sys * 100.0));
            long other = 0L;
            for (int i = 0; i < list.size(); i++) {
               Map.Entry<String, Long> en = list.get(i);
               if (i >= TOP_PER_WINDOW) {
                  other += en.getValue();
                  continue;
               }
               if (i > 0) {
                  sb.append(',');
               }
               sb.append('"').append(ProfSettings.esc(en.getKey())).append("\":").append(String.format(Locale.ROOT, "%.2f", en.getValue() / 1e6));
            }
            if (other > 0L) {
               sb.append(",\"<other>\":").append(String.format(Locale.ROOT, "%.2f", other / 1e6));
            }
            lines.add(sb.append("}}").toString());
         } catch (Throwable t) {
            if (unavailable == null) {
               unavailable = t.toString();
               Aeterna.LOG.warn("[AeternaProf/Threads] sampling failed: {}", t.toString());
            }
         }
      }

      void writeTotals(Path file, double durationSec) {
         try {
            List<Map.Entry<String, long[]>> list = new ArrayList<>(totals.entrySet());
            list.sort((a, b) -> Long.compare(b.getValue()[0], a.getValue()[0]));
            double wallMs = (System.nanoTime() - startNs) / 1e6;
            StringBuilder sb = new StringBuilder(4096);
            sb.append(String.format(Locale.ROOT,
               "{\"schemaVersion\": 1, \"durationSec\": %.2f, \"sampledWallMs\": %.1f, \"cores\": %d, \"unavailable\": %s, \"groups\": [", durationSec,
               wallMs, Runtime.getRuntime().availableProcessors(), unavailable == null ? "null" : "\"" + ProfSettings.esc(unavailable) + "\""));
            for (int i = 0; i < list.size(); i++) {
               Map.Entry<String, long[]> en = list.get(i);
               double ms = en.getValue()[0] / 1e6;
               if (i > 0) {
                  sb.append(',');
               }
               sb.append(String.format(Locale.ROOT, "\n  {\"group\": \"%s\", \"cpuMs\": %.1f, \"pctOfOneCore\": %.2f}", ProfSettings.esc(en.getKey()), ms,
                  wallMs > 0.0 ? 100.0 * ms / wallMs : 0.0));
            }
            sb.append("\n]}\n");
            Files.writeString(file, sb.toString(), StandardCharsets.UTF_8);
            Aeterna.LOG.info("[AeternaProf/Threads] wrote {} groups={}", file.getFileName(), list.size());
         } catch (Throwable t) {
            Aeterna.LOG.warn("[AeternaProf/Threads] totals write failed: {}", t.toString());
         }
      }
   }
}
