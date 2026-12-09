package io.github.aeterna.prof;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Driver-side submit/sync/swapchain telemetry (vkQueueSubmit2, vkWaitSemaphores, vkQueuePresentKHR, swapchain configure).
 * JFR cannot see native time, so this splits what the old "vkSubmit" number lumped together:
 * VulkanCommandEncoder.submit() = endCommandBuffer + vkQueueSubmit2 + awaitSubmitCompletion (frames-in-flight wait) + pool reset.
 *
 * Totals are monotonic (never reset); every consumer (profiler window line, summary, overlay) keeps its own snapshot
 * and takes deltas, so no consumer resets another's numbers. One "frame" = one present.
 * Writers are the Vulkan mixins; they run on whichever thread calls into RenderPearl (logged in {@link #submitThread} /
 * {@link #presentThread}, so a present moved to another thread, e.g. Polydium's PresentThread, shows up).
 */
public final class DriverStats {
   private DriverStats() {}

   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");

   /** Overlay wants live counters while the profiler is off. */
   public static volatile boolean live;

   public static boolean on() {
      return AeternaProfiler.active || live;
   }

   // --- monotonic totals, indices into T ---
   public static final int PRESENTS = 0;
   public static final int PRESENT_NS = 1;
   public static final int ACQUIRE_NS = 2;
   public static final int QUEUE_SUBMITS = 3;       // vkQueueSubmit2 calls (Submission.close)
   public static final int ENCODER_SUBMITS = 4;     // VulkanCommandEncoder.submit calls
   public static final int CMD_BUFFERS = 5;         // command buffers handed to vkQueueSubmit2
   public static final int SUBMIT_STAGES = 6;       // VkSubmitInfo2 entries
   public static final int WAIT_SEM_OPS = 7;        // semaphores the GPU waits on before running a submit
   public static final int SIGNAL_SEM_OPS = 8;
   public static final int DRIVER_SUBMIT_NS = 9;    // time inside vkQueueSubmit2KHR only
   public static final int ENC_SUBMIT_INCL_NS = 10; // whole VulkanCommandEncoder.submit (what old "submitUs" was)
   public static final int ENC_SUBMIT_EXCL_NS = 11; // same minus the frames-in-flight await nested in it
   public static final int AWAIT_CALLS = 12;        // awaitSubmitCompletion calls
   public static final int AWAIT_FAST = 13;         // ... that returned without calling vkWaitSemaphores
   public static final int AWAIT_NS = 14;
   public static final int SEM_WAIT_CALLS = 15;     // real vkWaitSemaphores calls
   public static final int SEM_WAIT_NS = 16;
   public static final int FENCE_AWAITS = 17;       // awaitSubmitCompletion outside submit (GpuFence: readbacks, queries)
   public static final int FENCE_AWAIT_NS = 18;
   public static final int PRESENT_SUBOPTIMAL = 19;
   public static final int PRESENT_OUT_OF_DATE = 20;
   public static final int SWAPCHAIN_RECREATES = 21;
   public static final int SWAPCHAIN_CONFIGURE_NS = 22;
   public static final int BLIT_NS = 23;
   public static final int H_SUBMIT = 24;           // HIST_BUCKETS: per-call vkQueueSubmit2 time
   public static final int HIST_BUCKETS = 10;
   public static final int H_SEMWAIT = H_SUBMIT + HIST_BUCKETS; // per-call vkWaitSemaphores time
   public static final int H_SUBMITS_PER_FRAME = H_SEMWAIT + HIST_BUCKETS; // 0,1,2,3,4,5+ queue submits per present
   public static final int SPF_BUCKETS = 6;
   public static final int H_CMDBUF_PER_SUBMIT = H_SUBMITS_PER_FRAME + SPF_BUCKETS; // 0,1,2,3,4,5+ command buffers per submit
   public static final int COUNT = H_CMDBUF_PER_SUBMIT + SPF_BUCKETS;

   public static final long[] T = new long[COUNT];

   /** Histogram edges are powers of two in microseconds (binning only, not a tunable): <8, <16, ... <2048, >=2048. */
   public static final String[] HIST_LABELS = {"<8us", "<16us", "<32us", "<64us", "<128us", "<256us", "<512us", "<1ms", "<2ms", ">=2ms"};

   public static int histBucket(long ns) {
      long us8 = (ns / 1000L) >> 3;
      if (us8 <= 0L) return 0;
      int b = 64 - Long.numberOfLeadingZeros(us8);
      return Math.min(HIST_BUCKETS - 1, b);
   }

   // --- swapchain state (render thread writes on configure; rare) ---
   public static String presentMode = "?";
   public static int imageCount;
   public static int width;
   public static int height;
   public static String lastReason = "-";
   public static long lastRecreateNs;
   public static String supportedModes = "?";
   public static String submitThread = "?";
   public static String presentThread = "?";
   private static final int MAX_EVENTS = 64;
   private static final ArrayDeque<String> EVENTS = new ArrayDeque<>(MAX_EVENTS);
   private static long submitsAtLastPresent;
   private static boolean wasSuboptimal;
   private static boolean wasOutOfDate;
   private static Thread lastSubmitThread;
   private static Thread lastPresentThread;

   // --- encoder submit nesting (await inside submit = frames-in-flight wait, outside = fence wait) ---
   private static int submitDepth;
   private static long awaitInsideSubmitNs;

   public static void onEncoderSubmitBegin() {
      submitDepth++;
      awaitInsideSubmitNs = 0L;
      Thread t = Thread.currentThread();
      if (t != lastSubmitThread) {
         lastSubmitThread = t;
         submitThread = t.getName();
         log("submitThread", "thread=" + submitThread);
      }
   }

   /** @return exclusive submit ns (minus the nested await) for the frame phase counters. */
   public static long onEncoderSubmitEnd(long inclNs) {
      if (submitDepth > 0) submitDepth--;
      long excl = Math.max(0L, inclNs - awaitInsideSubmitNs);
      T[ENCODER_SUBMITS]++;
      T[ENC_SUBMIT_INCL_NS] += inclNs;
      T[ENC_SUBMIT_EXCL_NS] += excl;
      awaitInsideSubmitNs = 0L;
      return excl;
   }

   public static void onAwait(long ns, boolean calledVk) {
      T[AWAIT_CALLS]++;
      T[AWAIT_NS] += ns;
      if (!calledVk) T[AWAIT_FAST]++;
      if (submitDepth > 0) {
         awaitInsideSubmitNs += ns;
      } else {
         T[FENCE_AWAITS]++;
         T[FENCE_AWAIT_NS] += ns;
      }
   }

   public static void onSemaphoreWait(long ns) {
      T[SEM_WAIT_CALLS]++;
      T[SEM_WAIT_NS] += ns;
      T[H_SEMWAIT + histBucket(ns)]++;
   }

   public static void onQueueSubmit(long driverNs, int stages, int cmdBufs, int waitOps, int signalOps) {
      T[QUEUE_SUBMITS]++;
      T[DRIVER_SUBMIT_NS] += driverNs;
      T[SUBMIT_STAGES] += stages;
      T[CMD_BUFFERS] += cmdBufs;
      T[WAIT_SEM_OPS] += waitOps;
      T[SIGNAL_SEM_OPS] += signalOps;
      T[H_SUBMIT + histBucket(driverNs)]++;
      T[H_CMDBUF_PER_SUBMIT + Math.min(SPF_BUCKETS - 1, cmdBufs)]++;
   }

   public static void onAcquire(long ns) {
      T[ACQUIRE_NS] += ns;
   }

   public static void onBlit(long ns) {
      T[BLIT_NS] += ns;
   }

   public static void onPresent(long ns, boolean suboptimal, boolean outOfDate) {
      T[PRESENTS]++;
      T[PRESENT_NS] += ns;
      long submits = T[QUEUE_SUBMITS] - submitsAtLastPresent;
      submitsAtLastPresent = T[QUEUE_SUBMITS];
      T[H_SUBMITS_PER_FRAME + (int)Math.min(SPF_BUCKETS - 1, Math.max(0L, submits))]++;
      Thread t = Thread.currentThread();
      if (t != lastPresentThread) {
         lastPresentThread = t;
         presentThread = t.getName();
         log("presentThread", "thread=" + presentThread);
      }
      if (suboptimal) T[PRESENT_SUBOPTIMAL]++;
      if (outOfDate) T[PRESENT_OUT_OF_DATE]++;
      if (suboptimal != wasSuboptimal || outOfDate != wasOutOfDate) {
         log("presentResult", "suboptimal=" + suboptimal + " outOfDate=" + outOfDate + " mode=" + presentMode + " images=" + imageCount + " focused=" + focused());
         wasSuboptimal = suboptimal;
         wasOutOfDate = outOfDate;
      }
   }

   /** Called on every swapchain (re)creation; logs always, and a separate change line when mode or image count changed. */
   public static void onSwapchainConfigured(String reason, String mode, int images, int w, int h, long ns, String supported) {
      T[SWAPCHAIN_RECREATES]++;
      T[SWAPCHAIN_CONFIGURE_NS] += ns;
      boolean changed = !mode.equals(presentMode) || images != imageCount;
      String prevMode = presentMode;
      int prevImages = imageCount;
      presentMode = mode;
      imageCount = images;
      width = w;
      height = h;
      lastReason = reason;
      lastRecreateNs = System.nanoTime();
      supportedModes = supported;
      wasSuboptimal = false;
      wasOutOfDate = false;
      log("configure", String.format(Locale.ROOT, "n=%d reason=%s mode=%s images=%d w=%d h=%d ms=%.2f focused=%s thread=%s supported=%s",
         T[SWAPCHAIN_RECREATES], reason, mode, images, w, h, ns / 1e6, focused(), Thread.currentThread().getName(), supported));
      if (changed) {
         log("change", "mode=" + prevMode + "->" + mode + " images=" + prevImages + "->" + images + " focused=" + focused());
      }
   }

   private static boolean focused() {
      try {
         return net.minecraft.client.Minecraft.getInstance().isWindowActive();
      } catch (Throwable t) {
         return false;
      }
   }

   private static void log(String event, String detail) {
      String line = "[AETERNA][SWAPCHAIN][" + event + "] " + detail;
      LOG.info(line);
      synchronized (EVENTS) {
         if (EVENTS.size() >= MAX_EVENTS) EVENTS.pollFirst();
         EVENTS.addLast(String.format(Locale.ROOT, "t=%.1fs %s %s", System.nanoTime() / 1e9, event, detail));
      }
      if (AeternaProfiler.active) {
         AeternaProfiler.event("swapchain", event + " " + detail, false);
      }
   }

   public static List<String> events() {
      synchronized (EVENTS) {
         return new ArrayList<>(EVENTS);
      }
   }

   public static void snapshot(long[] out) {
      System.arraycopy(T, 0, out, 0, COUNT);
   }

   // --- consumer helpers over a delta window [from, to] ---
   public static long d(long[] now, long[] from, int i) {
      return now[i] - from[i];
   }

   public static double perFrame(long[] now, long[] from, int i) {
      long f = now[PRESENTS] - from[PRESENTS];
      return f <= 0L ? 0.0 : (now[i] - from[i]) / (double)f;
   }

   public static double usPerFrame(long[] now, long[] from, int i) {
      return perFrame(now, from, i) / 1e3;
   }

   public static double usPerCall(long[] now, long[] from, int nsIdx, int callsIdx) {
      long c = now[callsIdx] - from[callsIdx];
      return c <= 0L ? 0.0 : (now[nsIdx] - from[nsIdx]) / 1e3 / c;
   }

   public static String histJson(long[] now, long[] from, int base, int n) {
      StringBuilder sb = new StringBuilder(96).append('[');
      for (int i = 0; i < n; i++) {
         if (i > 0) sb.append(',');
         sb.append(now[base + i] - from[base + i]);
      }
      return sb.append(']').toString();
   }

   /** Full JSON block for the /aeterna prof summary ("driverSync"). */
   public static String toJson(long[] now, long[] from) {
      StringBuilder sb = new StringBuilder(1536).append('{');
      sb.append(String.format(Locale.ROOT,
         "\"frames\": %d, \"queueSubmitsPerFrame\": %.3f, \"encoderSubmitsPerFrame\": %.3f, \"cmdBuffersPerSubmit\": %.3f, \"stagesPerSubmit\": %.3f, "
            + "\"waitSemOpsPerSubmit\": %.3f, \"signalSemOpsPerSubmit\": %.3f, "
            + "\"driverSubmitUsPerFrame\": %.2f, \"driverSubmitUsPerCall\": %.2f, \"encoderSubmitInclUsPerFrame\": %.2f, \"encoderSubmitExclUsPerFrame\": %.2f, "
            + "\"awaitsPerFrame\": %.3f, \"awaitFastPct\": %.1f, \"awaitUsPerFrame\": %.2f, \"semWaitsPerFrame\": %.3f, \"semWaitUsPerFrame\": %.2f, \"semWaitUsPerCall\": %.2f, "
            + "\"fenceAwaits\": %d, \"fenceAwaitUsTotal\": %.1f, \"presentUsPerFrame\": %.2f, \"acquireUsPerFrame\": %.2f, \"blitUsPerFrame\": %.2f, "
            + "\"presentSuboptimal\": %d, \"presentOutOfDate\": %d, \"swapchainRecreates\": %d, \"swapchainConfigureMsTotal\": %.2f, ",
         d(now, from, PRESENTS), perFrame(now, from, QUEUE_SUBMITS), perFrame(now, from, ENCODER_SUBMITS),
         ratio(now, from, CMD_BUFFERS, QUEUE_SUBMITS), ratio(now, from, SUBMIT_STAGES, QUEUE_SUBMITS),
         ratio(now, from, WAIT_SEM_OPS, QUEUE_SUBMITS), ratio(now, from, SIGNAL_SEM_OPS, QUEUE_SUBMITS),
         usPerFrame(now, from, DRIVER_SUBMIT_NS), usPerCall(now, from, DRIVER_SUBMIT_NS, QUEUE_SUBMITS),
         usPerFrame(now, from, ENC_SUBMIT_INCL_NS), usPerFrame(now, from, ENC_SUBMIT_EXCL_NS),
         perFrame(now, from, AWAIT_CALLS), pct(d(now, from, AWAIT_FAST), d(now, from, AWAIT_CALLS)), usPerFrame(now, from, AWAIT_NS),
         perFrame(now, from, SEM_WAIT_CALLS), usPerFrame(now, from, SEM_WAIT_NS), usPerCall(now, from, SEM_WAIT_NS, SEM_WAIT_CALLS),
         d(now, from, FENCE_AWAITS), d(now, from, FENCE_AWAIT_NS) / 1e3, usPerFrame(now, from, PRESENT_NS), usPerFrame(now, from, ACQUIRE_NS),
         usPerFrame(now, from, BLIT_NS), d(now, from, PRESENT_SUBOPTIMAL), d(now, from, PRESENT_OUT_OF_DATE), d(now, from, SWAPCHAIN_RECREATES),
         d(now, from, SWAPCHAIN_CONFIGURE_NS) / 1e6
      ));
      sb.append("\"histLabels\": [");
      for (int i = 0; i < HIST_BUCKETS; i++) {
         if (i > 0) sb.append(',');
         sb.append('"').append(HIST_LABELS[i]).append('"');
      }
      sb.append("], \"driverSubmitHist\": ").append(histJson(now, from, H_SUBMIT, HIST_BUCKETS));
      sb.append(", \"semWaitHist\": ").append(histJson(now, from, H_SEMWAIT, HIST_BUCKETS));
      sb.append(", \"submitsPerFrameHist0to5plus\": ").append(histJson(now, from, H_SUBMITS_PER_FRAME, SPF_BUCKETS));
      sb.append(", \"cmdBuffersPerSubmitHist0to5plus\": ").append(histJson(now, from, H_CMDBUF_PER_SUBMIT, SPF_BUCKETS));
      sb.append(String.format(Locale.ROOT, ", \"swapchain\": {\"presentMode\": \"%s\", \"images\": %d, \"width\": %d, \"height\": %d, \"lastReason\": \"%s\", \"supported\": \"%s\"}",
         presentMode, imageCount, width, height, lastReason, supportedModes));
      sb.append(String.format(Locale.ROOT, ", \"submitThread\": \"%s\", \"presentThread\": \"%s\"", esc(submitThread), esc(presentThread)));
      sb.append(", \"swapchainEvents\": [");
      List<String> ev = events();
      for (int i = 0; i < ev.size(); i++) {
         if (i > 0) sb.append(", ");
         sb.append('"').append(esc(ev.get(i))).append('"');
      }
      sb.append("]}");
      return sb.toString();
   }

   public static double ratio(long[] now, long[] from, int a, int b) {
      long db = now[b] - from[b];
      return db <= 0L ? 0.0 : (now[a] - from[a]) / (double)db;
   }

   public static double pct(long a, long b) {
      return b <= 0L ? 0.0 : 100.0 * a / b;
   }

   private static String esc(String s) {
      return s == null ? "" : s.replace("\\", "\\\\").replace("\"", "\\\"");
   }
}
