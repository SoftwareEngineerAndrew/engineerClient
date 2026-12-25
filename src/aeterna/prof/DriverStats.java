package io.github.aeterna.prof;

import io.github.aeterna.FrameClock;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLongArray;
import org.lwjgl.vulkan.KHRSwapchain;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Driver-side submit/sync/swapchain telemetry (vkQueueSubmit2, vkWaitSemaphores, vkQueuePresentKHR, swapchain configure).
 * JFR cannot see native time, so this splits what the old "vkSubmit" number lumped together:
 * VulkanCommandEncoder.submit() = endCommandBuffer + vkQueueSubmit2 + awaitSubmitCompletion (frames-in-flight wait) + pool reset.
 *
 * Totals are monotonic (never reset); every consumer (profiler window line, summary, overlay) keeps its own snapshot
 * and takes deltas, so no consumer resets another's numbers. One "frame" = one Minecraft.renderFrame while on() ({@link #onFrame}):
 * every per-frame value is divided by FRAMES, never by presents. Polydium's PresentThread presents outside
 * VulkanGpuSurface.present (ProfPolydiumPresentThreadMixin), so the vanilla present count reads 0 while the game renders.
 * Writers run on whichever thread calls into RenderPearl. The render thread (recorded by {@link #onFrame}) adds to the plain
 * {@link #T}; every other thread (Polydium's "Polydium Present" worker runs the frame's last vkQueueSubmit2 and the present) adds
 * to the atomic {@link #W}. {@link #snapshot} and {@link #total} merge both.
 */
public final class DriverStats {
   private DriverStats() {}

   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");

   /** Overlay wants live counters while the profiler is off. */
   public static volatile boolean live;

   public static boolean on() {
      return AeternaProfiler.active || live;
   }

   // --- monotonic totals, indices into T / W ---
   public static final int PRESENTS = 0;            // vanilla VulkanGpuSurface.present calls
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
   public static final int PRESENT_SUBOPTIMAL = 19; // any present path
   public static final int PRESENT_OUT_OF_DATE = 20;
   public static final int SWAPCHAIN_RECREATES = 21;
   public static final int SWAPCHAIN_CONFIGURE_NS = 22;
   public static final int BLIT_NS = 23;
   public static final int FRAMES = 24;             // Minecraft.renderFrame calls while on(): every per-frame denominator
   public static final int ACQUIRES = 25;           // acquireNextTexture calls (proves the acquire hook fires)
   public static final int BLITS = 26;              // blitFromTexture calls
   public static final int OFF_THREAD_SUBMITS = 27; // vkQueueSubmit2 calls off the render thread (Polydium's worker submits the frame's last one)
   // PT_ = Polydium PresentThread
   public static final int PT_WORKER_PRESENTS = 28; // queuePresent on Polydium's worker thread
   public static final int PT_WORKER_PRESENT_NS = 29;
   public static final int PT_INLINE_PRESENTS = 30; // queuePresent on the render thread (Polydium's FramePath picked inline)
   public static final int PT_INLINE_PRESENT_NS = 31;
   public static final int PT_WAITS = 32;           // render-thread PresentThread.await calls (every Polydium drain; idle worker = returns at once)
   public static final int PT_WAIT_NS = 33;
   public static final int PT_WAIT_IN_SUBMIT_NS = 34; // part of PT_WAIT_NS nested in VulkanCommandEncoder.submit (so inside ENC_SUBMIT_*)
   public static final int PRESENT_THREAD_SWITCHES = 35; // consecutive presents on different threads
   public static final int OFF_THREAD_SUBMIT_NS = 36; // part of DRIVER_SUBMIT_NS spent off the render thread
   public static final int H_SUBMIT = 37;           // HIST_BUCKETS: per-call vkQueueSubmit2 time
   public static final int HIST_BUCKETS = 10;
   public static final int H_SEMWAIT = H_SUBMIT + HIST_BUCKETS; // per-call vkWaitSemaphores time
   public static final int H_SUBMITS_PER_FRAME = H_SEMWAIT + HIST_BUCKETS; // 0,1,2,3,4,5+ queue submits per frame (taken at onFrame)
   public static final int SPF_BUCKETS = 6;
   public static final int H_CMDBUF_PER_SUBMIT = H_SUBMITS_PER_FRAME + SPF_BUCKETS; // 0,1,2,3,4,5+ command buffers per submit
   public static final int H_PT_PRESENT = H_CMDBUF_PER_SUBMIT + SPF_BUCKETS; // per-call Polydium queuePresent time
   public static final int H_PT_WAIT = H_PT_PRESENT + HIST_BUCKETS;          // per-call PresentThread.await time
   public static final int COUNT = H_PT_WAIT + HIST_BUCKETS;

   /** Render-thread part of every total (plain adds). Other threads add to W: read totals through snapshot / total. */
   public static final long[] T = new long[COUNT];
   private static final AtomicLongArray W = new AtomicLongArray(COUNT);
   private static volatile Thread owner;

   /** Histogram edges are powers of two in microseconds (binning only, not a tunable): <8, <16, ... <2048, >=2048. */
   public static final String[] HIST_LABELS = {"<8us", "<16us", "<32us", "<64us", "<128us", "<256us", "<512us", "<1ms", "<2ms", ">=2ms"};

   public static final String PATH_VANILLA = "vanilla";
   public static final String PATH_POLYDIUM_WORKER = "polydium-present-thread";
   public static final String PATH_POLYDIUM_INLINE = "polydium-inline";
   public static final String PATH_MIXED = "mixed";
   public static final String PATH_UNHOOKED = "unhooked";
   public static final String PATH_NONE = "none";
   public static final String PATH_IDLE = "idle";
   public static final String HOOK_HOOKED = "hooked";
   public static final String HOOK_UNHOOKED = "unhooked";
   public static final String HOOK_IDLE = "idle";

   static final String DEFINITIONS = "frames = Minecraft.renderFrame calls while the profiler or Driver Sync HUD was on; every per-frame value"
      + " is divided by frames (dumps without perFrameBasis divided by vanilla presents, which stay 0 under Polydium's present thread, so"
      + " their per-frame values read 0). encoderSubmitExcl = VulkanCommandEncoder.submit minus the frames-in-flight awaitSubmitCompletion"
      + " nested in it, since commit 153aca86 (2026-12-08 23:01 -08:00 = 2026-12-09 07:01 UTC); before it the profiler's submit numbers"
      + " (windows submitUs, worst-frame submitMs) were inclusive, so compare older dumps with encoderSubmitIncl, never Excl. Under"
      + " Polydium the frame's last submit still holds the present hand-off (handoffWaitInSubmit, now excluded from"
      + " encoderSubmitExcl as well, and, on inline frames, the inline vkQueueSubmit2 + present)."
      + " presents = vanilla VulkanGpuSurface.present (presentsVanilla, timed as presentUs) + Polydium PresentThread.queuePresent"
      + " (presentsPolydiumWorker on its worker thread, presentsPolydiumInline on the render thread, each timed on its own)."
      + " presentPath: vanilla | polydium-present-thread (Polydium presented, some or all on its worker) | polydium-inline (Polydium"
      + " presented, all on the render thread) | mixed (vanilla and Polydium presents in one window) | unhooked (images acquired or"
      + " blitted but no present hook fired) | none (frames but nothing acquired, blitted or presented, e.g. minimized) | idle (no frames)."
      + " handoffWait = render thread inside Polydium's PresentThread.await, waiting for the worker's previous submit + present (drain ="
      + " await + a failure check, timed once); every drain counts (hand-off, each render-thread vkQueueSubmit2, acquire, configure,"
      + " waitIdle), most return at once, so handoffWaitsPerFrame counts calls and handoffWaitHist shows which ones waited."
      + " offThreadQueueSubmits / offThreadDriverSubmitUs = the vkQueueSubmit2 calls / time off the render thread (Polydium hands the"
      + " frame's last submit to its worker); driverSubmit counts every thread, so the render thread's own share is the difference."
      + " submitsPerFrameHist counts submits finished between two renderFrame starts: a worker submit lands in the frame it finished in."
      + " acquireHook / blitHook / handoffWaitHook: hooked | unhooked (presents that need the call but no call seen: the us value is"
      + " null, not 0) | idle. presentSuboptimal / presentOutOfDate: the vanilla hook counts presents after which the swapchain flags"
      + " are set, the Polydium hook counts the VkResult (OUT_OF_DATE counts in both, as vanilla flags both)."
      + " Counters written off the render thread are atomic and merged into every snapshot.";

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
   /** Thread of the latest present, any path. */
   public static volatile String presentThread = "?";
   /** Off-render thread that ran Polydium presents ("-" = none seen). */
   public static volatile String presentWorkerThread = "-";
   private static final int MAX_EVENTS = 64;
   private static final ArrayDeque<String> EVENTS = new ArrayDeque<>(MAX_EVENTS);
   private static final Set<String> SEEN_PRESENT_THREADS = ConcurrentHashMap.newKeySet();
   private static long submitsAtLastFrame;
   private static long lastFrameSeq = Long.MIN_VALUE;
   private static boolean wasSuboptimal;
   private static boolean wasOutOfDate;
   private static volatile boolean ptWasSuboptimal;
   private static volatile boolean ptWasOutOfDate;
   private static Thread lastSubmitThread;
   private static volatile Thread lastPresentThread;
   private static volatile boolean warnedPresentUnhooked;
   private static volatile boolean warnedAcquireUnhooked;
   private static volatile boolean warnedBlitUnhooked;
   private static volatile boolean warnedWaitUnhooked;

   // --- encoder submit nesting (await inside submit = frames-in-flight / hand-off wait, outside = fence wait); render thread ---
   private static int submitDepth;
   private static long awaitInsideSubmitNs;
   private static long handoffWaitInsideSubmitNs;

   /** True on the thread that last called onFrame (the render thread). */
   public static boolean onRenderThread() {
      return Thread.currentThread() == owner;
   }

   private static void add(boolean own, int i, long v) {
      if (own) {
         T[i] += v;
      } else {
         W.getAndAdd(i, v);
      }
   }

   /** One total including every thread's part. */
   public static long total(int i) {
      return T[i] + W.get(i);
   }

   /** Render thread, Minecraft.renderFrame HEAD while on(): closes the previous frame. */
   public static void onFrame() {
      onFrame(FrameClock.frames());
   }

   /**
    * frameSeq = renderFrame calls so far (FrameClock). The submits-per-frame histogram only takes a frame whose start was seen too
    * (seq advanced by exactly one), never the partial frame in which on() turned true.
    */
   public static void onFrame(long frameSeq) {
      Thread t = Thread.currentThread();
      if (owner != t) {
         owner = t;
      }
      T[FRAMES]++;
      long submits = total(QUEUE_SUBMITS);
      if (frameSeq == lastFrameSeq + 1L) {
         T[H_SUBMITS_PER_FRAME + (int)Math.min(SPF_BUCKETS - 1, Math.max(0L, submits - submitsAtLastFrame))]++;
      }
      submitsAtLastFrame = submits;
      lastFrameSeq = frameSeq;
   }

   public static void onEncoderSubmitBegin() {
      submitDepth++;
      awaitInsideSubmitNs = 0L;
      handoffWaitInsideSubmitNs = 0L;
      Thread t = Thread.currentThread();
      if (t != lastSubmitThread) {
         lastSubmitThread = t;
         submitThread = t.getName();
         log("submitThread", "thread=" + submitThread);
      }
   }

   /** @return exclusive submit ns (minus the nested frames-in-flight and Polydium hand-off waits) for the frame phase counters. */
   public static long onEncoderSubmitEnd(long inclNs) {
      if (submitDepth > 0) submitDepth--;
      long excl = Math.max(0L, inclNs - awaitInsideSubmitNs - handoffWaitInsideSubmitNs);
      boolean own = onRenderThread();
      add(own, ENCODER_SUBMITS, 1L);
      add(own, ENC_SUBMIT_INCL_NS, inclNs);
      add(own, ENC_SUBMIT_EXCL_NS, excl);
      awaitInsideSubmitNs = 0L;
      handoffWaitInsideSubmitNs = 0L;
      return excl;
   }

   public static void onAwait(long ns, boolean calledVk) {
      boolean own = onRenderThread();
      add(own, AWAIT_CALLS, 1L);
      add(own, AWAIT_NS, ns);
      if (!calledVk) add(own, AWAIT_FAST, 1L);
      if (submitDepth > 0) {
         awaitInsideSubmitNs += ns;
      } else {
         add(own, FENCE_AWAITS, 1L);
         add(own, FENCE_AWAIT_NS, ns);
      }
   }

   public static void onSemaphoreWait(long ns) {
      boolean own = onRenderThread();
      add(own, SEM_WAIT_CALLS, 1L);
      add(own, SEM_WAIT_NS, ns);
      add(own, H_SEMWAIT + histBucket(ns), 1L);
   }

   public static void onQueueSubmit(long driverNs, int stages, int cmdBufs, int waitOps, int signalOps) {
      Thread o = owner;
      boolean own = Thread.currentThread() == o;
      add(own, QUEUE_SUBMITS, 1L);
      if (!own && o != null) {
         W.getAndIncrement(OFF_THREAD_SUBMITS);
         W.getAndAdd(OFF_THREAD_SUBMIT_NS, driverNs);
      }
      add(own, DRIVER_SUBMIT_NS, driverNs);
      add(own, SUBMIT_STAGES, stages);
      add(own, CMD_BUFFERS, cmdBufs);
      add(own, WAIT_SEM_OPS, waitOps);
      add(own, SIGNAL_SEM_OPS, signalOps);
      add(own, H_SUBMIT + histBucket(driverNs), 1L);
      add(own, H_CMDBUF_PER_SUBMIT + Math.min(SPF_BUCKETS - 1, cmdBufs), 1L);
   }

   public static void onAcquire(long ns) {
      boolean own = onRenderThread();
      add(own, ACQUIRES, 1L);
      add(own, ACQUIRE_NS, ns);
   }

   public static void onBlit(long ns) {
      boolean own = onRenderThread();
      add(own, BLITS, 1L);
      add(own, BLIT_NS, ns);
   }

   /** Vanilla VulkanGpuSurface.present (ProfVulkanSurfaceMixin); flags are the surface's after the present. */
   public static void onPresent(long ns, boolean suboptimal, boolean outOfDate) {
      Thread t = Thread.currentThread();
      boolean own = t == owner;
      add(own, PRESENTS, 1L);
      add(own, PRESENT_NS, ns);
      if (suboptimal) add(own, PRESENT_SUBOPTIMAL, 1L);
      if (outOfDate) add(own, PRESENT_OUT_OF_DATE, 1L);
      notePresentThread(t, own, PATH_VANILLA);
      if (suboptimal != wasSuboptimal || outOfDate != wasOutOfDate) {
         wasSuboptimal = suboptimal;
         wasOutOfDate = outOfDate;
         log("presentResult", "path=" + PATH_VANILLA + " suboptimal=" + suboptimal + " outOfDate=" + outOfDate + " mode=" + presentMode
            + " images=" + imageCount + " focused=" + focused());
      }
   }

   /** Polydium PresentThread.queuePresent returned vkResult after ns, on its worker or inline on the render thread. */
   public static void onPolydiumPresent(long ns, int vkResult) {
      Thread t = Thread.currentThread();
      boolean own = t == owner;
      add(own, own ? PT_INLINE_PRESENTS : PT_WORKER_PRESENTS, 1L);
      add(own, own ? PT_INLINE_PRESENT_NS : PT_WORKER_PRESENT_NS, ns);
      add(own, H_PT_PRESENT + histBucket(ns), 1L);
      // the flags VulkanGpuSurface sets from this result: out of date sets both
      boolean outOfDate = vkResult == KHRSwapchain.VK_ERROR_OUT_OF_DATE_KHR;
      boolean suboptimal = outOfDate || vkResult == KHRSwapchain.VK_SUBOPTIMAL_KHR;
      if (suboptimal) add(own, PRESENT_SUBOPTIMAL, 1L);
      if (outOfDate) add(own, PRESENT_OUT_OF_DATE, 1L);
      String path = own ? PATH_POLYDIUM_INLINE : PATH_POLYDIUM_WORKER;
      notePresentThread(t, own, path);
      if (suboptimal != ptWasSuboptimal || outOfDate != ptWasOutOfDate) {
         ptWasSuboptimal = suboptimal;
         ptWasOutOfDate = outOfDate;
         // no focused(): may run off the render thread
         log("presentResult", "path=" + path + " vkResult=" + vkResult + " suboptimal=" + suboptimal + " outOfDate=" + outOfDate
            + " mode=" + presentMode + " images=" + imageCount);
      }
   }

   /** Render thread spent ns in Polydium's PresentThread.await (waiting for the worker's previous submit + present, or not at all). */
   public static void onPolydiumWait(long ns) {
      boolean own = onRenderThread();
      add(own, PT_WAITS, 1L);
      add(own, PT_WAIT_NS, ns);
      add(own, H_PT_WAIT + histBucket(ns), 1L);
      if (own && submitDepth > 0) {
         T[PT_WAIT_IN_SUBMIT_NS] += ns;
         handoffWaitInsideSubmitNs += ns;
      }
   }

   // Presents never overlap (Polydium drains its worker before presenting anywhere else), so last/name stay consistent.
   private static void notePresentThread(Thread t, boolean own, String path) {
      Thread last = lastPresentThread;
      if (t == last) {
         return;
      }
      lastPresentThread = t;
      String name = t.getName();
      presentThread = name;
      if (!own && owner != null) {
         presentWorkerThread = name;
      }
      if (last != null) {
         add(own, PRESENT_THREAD_SWITCHES, 1L);
      }
      // switches between the worker and inline are counted, not logged: each thread is logged once
      if (SEEN_PRESENT_THREADS.add(name)) {
         log("presentThread", "thread=" + name + " path=" + path + " renderThread=" + own);
      }
   }

   /** Called on every swapchain (re)creation; logs always, and a separate change line when mode or image count changed. */
   public static void onSwapchainConfigured(String reason, String mode, int images, int w, int h, long ns, String supported) {
      boolean own = onRenderThread();
      add(own, SWAPCHAIN_RECREATES, 1L);
      add(own, SWAPCHAIN_CONFIGURE_NS, ns);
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
      ptWasSuboptimal = false;
      ptWasOutOfDate = false;
      log("configure", String.format(Locale.ROOT, "n=%d reason=%s mode=%s images=%d w=%d h=%d ms=%.2f focused=%s thread=%s supported=%s",
         total(SWAPCHAIN_RECREATES), reason, mode, images, w, h, ns / 1e6, focused(), Thread.currentThread().getName(), supported));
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
      for (int i = 0; i < COUNT; i++) {
         out[i] = T[i] + W.get(i);
      }
   }

   // --- consumer helpers over a delta window [from, to] ---
   public static long d(long[] now, long[] from, int i) {
      return now[i] - from[i];
   }

   public static double perFrame(long[] now, long[] from, int i) {
      long f = now[FRAMES] - from[FRAMES];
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

   /** Presents of the window over every hooked path. */
   public static long allPresents(long[] now, long[] from) {
      return d(now, from, PRESENTS) + d(now, from, PT_WORKER_PRESENTS) + d(now, from, PT_INLINE_PRESENTS);
   }

   /** Which hook saw the window's presents (see DEFINITIONS). */
   public static String presentPath(long[] now, long[] from) {
      long vanilla = d(now, from, PRESENTS);
      long worker = d(now, from, PT_WORKER_PRESENTS);
      long inline = d(now, from, PT_INLINE_PRESENTS);
      // Polydium's FramePath moves presents between its worker and inline on its own: both are its present thread
      if (vanilla > 0L && worker + inline > 0L) return PATH_MIXED;
      if (vanilla > 0L) return PATH_VANILLA;
      if (worker > 0L) return PATH_POLYDIUM_WORKER;
      if (inline > 0L) return PATH_POLYDIUM_INLINE;
      if (d(now, from, FRAMES) <= 0L) return PATH_IDLE;
      return d(now, from, ACQUIRES) > 0L || d(now, from, BLITS) > 0L ? PATH_UNHOOKED : PATH_NONE;
   }

   /**
    * hooked | unhooked (the window had presents that need this call, yet it never fired) | idle. callsIdx = ACQUIRES or BLITS (every
    * presented frame) or PT_WAITS (every Polydium present: its hand-off always drains first).
    */
   public static String hookState(long[] now, long[] from, int callsIdx) {
      return unhooked(now, from, callsIdx) ? HOOK_UNHOOKED : d(now, from, callsIdx) > 0L ? HOOK_HOOKED : HOOK_IDLE;
   }

   private static boolean unhooked(long[] now, long[] from, int callsIdx) {
      if (d(now, from, callsIdx) > 0L) return false;
      long expected = callsIdx == PT_WAITS ? d(now, from, PT_WORKER_PRESENTS) + d(now, from, PT_INLINE_PRESENTS) : allPresents(now, from);
      return expected > 0L;
   }

   // JSON number, or null when the hook is unhooked (a 0 there would read as "free")
   private static String usPerFrameOrNull(long[] now, long[] from, int nsIdx, int callsIdx, String fmt) {
      return unhooked(now, from, callsIdx) ? "null" : String.format(Locale.ROOT, fmt, usPerFrame(now, from, nsIdx));
   }

   /** Overlay text: "<n>us" per frame or "unhooked". */
   public static String hudUs(long[] now, long[] from, int nsIdx, int callsIdx) {
      return unhooked(now, from, callsIdx) ? HOOK_UNHOOKED : String.format(Locale.ROOT, "%.0fus", usPerFrame(now, from, nsIdx));
   }

   // Runtime tripwire: a hook that stops firing (renamed target, another mod moving the call) is logged once, loudly.
   private static void tripwire(long[] now, long[] from) {
      if (!warnedPresentUnhooked && PATH_UNHOOKED.equals(presentPath(now, from))) {
         warnedPresentUnhooked = true;
         LOG.warn("[AETERNA][DRIVER][unhooked] hook=present frames={} acquires={} blits={} presentThread={}",
            d(now, from, FRAMES), d(now, from, ACQUIRES), d(now, from, BLITS), presentThread);
      }
      if (!warnedAcquireUnhooked && unhooked(now, from, ACQUIRES)) {
         warnedAcquireUnhooked = true;
         LOG.warn("[AETERNA][DRIVER][unhooked] hook=acquire frames={} presents={} path={}", d(now, from, FRAMES), allPresents(now, from), presentPath(now, from));
      }
      if (!warnedBlitUnhooked && unhooked(now, from, BLITS)) {
         warnedBlitUnhooked = true;
         LOG.warn("[AETERNA][DRIVER][unhooked] hook=blit frames={} presents={} path={}", d(now, from, FRAMES), allPresents(now, from), presentPath(now, from));
      }
      if (!warnedWaitUnhooked && unhooked(now, from, PT_WAITS)) {
         warnedWaitUnhooked = true;
         LOG.warn("[AETERNA][DRIVER][unhooked] hook=polydiumAwait frames={} polydiumPresents={} path={}", d(now, from, FRAMES),
            d(now, from, PT_WORKER_PRESENTS) + d(now, from, PT_INLINE_PRESENTS), presentPath(now, from));
      }
   }

   /** Per-second "drv" object of /aeterna prof windows.jsonl (AeternaProfiler.driverWindowJson); old keys first, unchanged. */
   public static String windowJson(long[] n, long[] f) {
      tripwire(n, f);
      return String.format(Locale.ROOT,
         "{\"presents\":%d,\"submitsPerFrame\":%.2f,\"cmdBufsPerSubmit\":%.2f,\"drvSubmitUs\":%.1f,\"drvSubmitUsPerCall\":%.1f,\"submitInclUs\":%.1f,\"submitExclUs\":%.1f,"
            + "\"semWaitsPerFrame\":%.2f,\"semWaitUs\":%.1f,\"awaitFastPct\":%.0f,\"fenceAwaits\":%d,\"presentUs\":%.1f,\"acquireUs\":%s,\"subopt\":%d,\"ood\":%d,"
            + "\"recreates\":%d,\"mode\":\"%s\",\"images\":%d,\"submitHist\":%s,"
            + "\"frames\":%d,\"presentPath\":\"%s\",\"presentsVanilla\":%d,\"ptWorkerPresents\":%d,\"ptInlinePresents\":%d,\"ptWorkerPresentUs\":%.1f,"
            + "\"ptInlinePresentUs\":%.1f,\"handoffWaitUs\":%s,\"handoffWaitsPerFrame\":%.2f,\"handoffWaitInSubmitUs\":%.1f,\"offThreadSubmitsPerFrame\":%.2f,"
            + "\"offThreadDrvSubmitUs\":%.1f,\"blitUs\":%s,\"acquireHook\":\"%s\",\"blitHook\":\"%s\",\"handoffWaitHook\":\"%s\",\"presentThreadSwitches\":%d}",
         allPresents(n, f), perFrame(n, f, QUEUE_SUBMITS), ratio(n, f, CMD_BUFFERS, QUEUE_SUBMITS),
         usPerFrame(n, f, DRIVER_SUBMIT_NS), usPerCall(n, f, DRIVER_SUBMIT_NS, QUEUE_SUBMITS),
         usPerFrame(n, f, ENC_SUBMIT_INCL_NS), usPerFrame(n, f, ENC_SUBMIT_EXCL_NS),
         perFrame(n, f, SEM_WAIT_CALLS), usPerFrame(n, f, SEM_WAIT_NS), pct(d(n, f, AWAIT_FAST), d(n, f, AWAIT_CALLS)),
         d(n, f, FENCE_AWAITS), usPerFrame(n, f, PRESENT_NS), usPerFrameOrNull(n, f, ACQUIRE_NS, ACQUIRES, "%.1f"),
         d(n, f, PRESENT_SUBOPTIMAL), d(n, f, PRESENT_OUT_OF_DATE),
         d(n, f, SWAPCHAIN_RECREATES), esc(presentMode), imageCount, histJson(n, f, H_SUBMIT, HIST_BUCKETS),
         d(n, f, FRAMES), presentPath(n, f), d(n, f, PRESENTS), d(n, f, PT_WORKER_PRESENTS), d(n, f, PT_INLINE_PRESENTS),
         usPerFrame(n, f, PT_WORKER_PRESENT_NS), usPerFrame(n, f, PT_INLINE_PRESENT_NS),
         usPerFrameOrNull(n, f, PT_WAIT_NS, PT_WAITS, "%.1f"), perFrame(n, f, PT_WAITS), usPerFrame(n, f, PT_WAIT_IN_SUBMIT_NS),
         perFrame(n, f, OFF_THREAD_SUBMITS), usPerFrame(n, f, OFF_THREAD_SUBMIT_NS), usPerFrameOrNull(n, f, BLIT_NS, BLITS, "%.1f"),
         hookState(n, f, ACQUIRES), hookState(n, f, BLITS), hookState(n, f, PT_WAITS), d(n, f, PRESENT_THREAD_SWITCHES)
      );
   }

   /** Full JSON block for the /aeterna prof summary ("driverSync"). */
   public static String toJson(long[] now, long[] from) {
      tripwire(now, from);
      StringBuilder sb = new StringBuilder(6144).append('{');
      sb.append(String.format(Locale.ROOT,
         "\"frames\": %d, \"queueSubmitsPerFrame\": %.3f, \"encoderSubmitsPerFrame\": %.3f, \"cmdBuffersPerSubmit\": %.3f, \"stagesPerSubmit\": %.3f, "
            + "\"waitSemOpsPerSubmit\": %.3f, \"signalSemOpsPerSubmit\": %.3f, "
            + "\"driverSubmitUsPerFrame\": %.2f, \"driverSubmitUsPerCall\": %.2f, \"encoderSubmitInclUsPerFrame\": %.2f, \"encoderSubmitExclUsPerFrame\": %.2f, "
            + "\"awaitsPerFrame\": %.3f, \"awaitFastPct\": %.1f, \"awaitUsPerFrame\": %.2f, \"semWaitsPerFrame\": %.3f, \"semWaitUsPerFrame\": %.2f, \"semWaitUsPerCall\": %.2f, "
            + "\"fenceAwaits\": %d, \"fenceAwaitUsTotal\": %.1f, \"presentUsPerFrame\": %.2f, \"acquireUsPerFrame\": %s, \"blitUsPerFrame\": %s, "
            + "\"presentSuboptimal\": %d, \"presentOutOfDate\": %d, \"swapchainRecreates\": %d, \"swapchainConfigureMsTotal\": %.2f, ",
         d(now, from, FRAMES), perFrame(now, from, QUEUE_SUBMITS), perFrame(now, from, ENCODER_SUBMITS),
         ratio(now, from, CMD_BUFFERS, QUEUE_SUBMITS), ratio(now, from, SUBMIT_STAGES, QUEUE_SUBMITS),
         ratio(now, from, WAIT_SEM_OPS, QUEUE_SUBMITS), ratio(now, from, SIGNAL_SEM_OPS, QUEUE_SUBMITS),
         usPerFrame(now, from, DRIVER_SUBMIT_NS), usPerCall(now, from, DRIVER_SUBMIT_NS, QUEUE_SUBMITS),
         usPerFrame(now, from, ENC_SUBMIT_INCL_NS), usPerFrame(now, from, ENC_SUBMIT_EXCL_NS),
         perFrame(now, from, AWAIT_CALLS), pct(d(now, from, AWAIT_FAST), d(now, from, AWAIT_CALLS)), usPerFrame(now, from, AWAIT_NS),
         perFrame(now, from, SEM_WAIT_CALLS), usPerFrame(now, from, SEM_WAIT_NS), usPerCall(now, from, SEM_WAIT_NS, SEM_WAIT_CALLS),
         d(now, from, FENCE_AWAITS), d(now, from, FENCE_AWAIT_NS) / 1e3, usPerFrame(now, from, PRESENT_NS),
         usPerFrameOrNull(now, from, ACQUIRE_NS, ACQUIRES, "%.2f"), usPerFrameOrNull(now, from, BLIT_NS, BLITS, "%.2f"),
         d(now, from, PRESENT_SUBOPTIMAL), d(now, from, PRESENT_OUT_OF_DATE), d(now, from, SWAPCHAIN_RECREATES),
         d(now, from, SWAPCHAIN_CONFIGURE_NS) / 1e6
      ));
      sb.append(String.format(Locale.ROOT,
         "\"perFrameBasis\": \"frames\", \"presents\": %d, \"presentPath\": \"%s\", \"presentsVanilla\": %d, \"presentsPolydiumWorker\": %d, "
            + "\"presentsPolydiumInline\": %d, \"presentThreadSwitches\": %d, \"polydiumWorkerPresentUsPerFrame\": %.2f, \"polydiumWorkerPresentUsPerCall\": %.2f, "
            + "\"polydiumInlinePresentUsPerFrame\": %.2f, \"polydiumInlinePresentUsPerCall\": %.2f, \"handoffWaitsPerFrame\": %.3f, "
            + "\"handoffWaitUsPerFrame\": %s, \"handoffWaitUsPerCall\": %.2f, \"handoffWaitInSubmitUsPerFrame\": %.2f, "
            + "\"offThreadQueueSubmitsPerFrame\": %.3f, \"offThreadDriverSubmitUsPerFrame\": %.2f, \"acquiresPerFrame\": %.3f, \"blitsPerFrame\": %.3f, "
            + "\"acquireHook\": \"%s\", \"blitHook\": \"%s\", \"handoffWaitHook\": \"%s\", ",
         allPresents(now, from), presentPath(now, from), d(now, from, PRESENTS), d(now, from, PT_WORKER_PRESENTS),
         d(now, from, PT_INLINE_PRESENTS), d(now, from, PRESENT_THREAD_SWITCHES),
         usPerFrame(now, from, PT_WORKER_PRESENT_NS), usPerCall(now, from, PT_WORKER_PRESENT_NS, PT_WORKER_PRESENTS),
         usPerFrame(now, from, PT_INLINE_PRESENT_NS), usPerCall(now, from, PT_INLINE_PRESENT_NS, PT_INLINE_PRESENTS),
         perFrame(now, from, PT_WAITS), usPerFrameOrNull(now, from, PT_WAIT_NS, PT_WAITS, "%.2f"), usPerCall(now, from, PT_WAIT_NS, PT_WAITS),
         usPerFrame(now, from, PT_WAIT_IN_SUBMIT_NS), perFrame(now, from, OFF_THREAD_SUBMITS), usPerFrame(now, from, OFF_THREAD_SUBMIT_NS),
         perFrame(now, from, ACQUIRES), perFrame(now, from, BLITS), hookState(now, from, ACQUIRES), hookState(now, from, BLITS),
         hookState(now, from, PT_WAITS)
      ));
      sb.append("\"histLabels\": [");
      for (int i = 0; i < HIST_BUCKETS; i++) {
         if (i > 0) sb.append(',');
         sb.append('"').append(HIST_LABELS[i]).append('"');
      }
      sb.append("], \"driverSubmitHist\": ").append(histJson(now, from, H_SUBMIT, HIST_BUCKETS));
      sb.append(", \"semWaitHist\": ").append(histJson(now, from, H_SEMWAIT, HIST_BUCKETS));
      sb.append(", \"polydiumPresentHist\": ").append(histJson(now, from, H_PT_PRESENT, HIST_BUCKETS));
      sb.append(", \"handoffWaitHist\": ").append(histJson(now, from, H_PT_WAIT, HIST_BUCKETS));
      sb.append(", \"submitsPerFrameHist0to5plus\": ").append(histJson(now, from, H_SUBMITS_PER_FRAME, SPF_BUCKETS));
      sb.append(", \"cmdBuffersPerSubmitHist0to5plus\": ").append(histJson(now, from, H_CMDBUF_PER_SUBMIT, SPF_BUCKETS));
      sb.append(String.format(Locale.ROOT, ", \"swapchain\": {\"presentMode\": \"%s\", \"images\": %d, \"width\": %d, \"height\": %d, \"lastReason\": \"%s\", \"supported\": \"%s\"}",
         esc(presentMode), imageCount, width, height, esc(lastReason), esc(supportedModes)));
      sb.append(String.format(Locale.ROOT, ", \"submitThread\": \"%s\", \"presentThread\": \"%s\", \"presentWorkerThread\": \"%s\"",
         esc(submitThread), esc(presentThread), esc(presentWorkerThread)));
      sb.append(", \"definitions\": \"").append(esc(DEFINITIONS)).append('"');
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
