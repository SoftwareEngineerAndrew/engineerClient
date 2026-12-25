package io.github.aeterna.prof;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.device.GpuDevice;
import com.mojang.renderpearl.backend.vulkan.VulkanCommandEncoder;
import io.github.aeterna.Aeterna;
import java.nio.IntBuffer;
import java.nio.LongBuffer;
import java.util.Locale;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicLongArray;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryStack;
import org.lwjgl.vulkan.EXTCalibratedTimestamps;
import org.lwjgl.vulkan.VkCalibratedTimestampInfoEXT;
import org.lwjgl.vulkan.VkDevice;
import org.lwjgl.vulkan.VkPhysicalDevice;

/**
 * P1 step 1 (PERF_PLAN_1211): one frame's path from the render thread's hand-off to the GPU finishing it, every point on the
 * System.nanoTime clock, keyed by the encoder's submit index N (= the timeline-semaphore value frame N signals; submit() then
 * waits for N-1, javap 26.3). Per N:
 *   handoff      render thread enters VulkanCommandEncoder.submit (frame N's commands are done)
 *   qsStart/End  vkQueueSubmit2 for N, on whichever thread ran it (Polydium's present worker for most frames)
 *   presStart/End the present that followed N's submit
 *   gpuBegin/End GPU timestamps (stage ALL_COMMANDS) at the top and bottom of N's main command buffer, converted through
 *                VK_EXT_calibrated_timestamps (DEVICE + QUERY_PERFORMANCE_COUNTER) to nanoTime
 *   waitStart/End the render thread's real vkWaitSemaphores on N (inside submit(N+1)); absent = N was already done
 * Derived per frame and split by waited / not waited, so the dump shows what a waited frame was late on: worker queueing
 * (workerDelay), the submit call, GPU queue latency (gpuQueue), GPU work (gpuSpan) or the wake after the GPU finished (wake).
 * L1 (Q00c): input events (SDL's own event timestamp, mapped to nanoTime) are attached to the frame whose pollEvents consumed
 * them; inputAge = consume - event, <kind>ToVisible = max(gpuEnd, presentEnd) of that frame - event: the earliest the screen can
 * show it (a lower bound for anything vanilla applies on a later tick: attack swing and hotbar keys, L2/L3).
 * Runs only while the profiler is active. Its own cost: two timestamp writes per frame, one calibration per second; the begin
 * timestamp makes the next command buffer begin at submit() return instead of at the frame's first command.
 * Threads: the render thread writes handoff/gpu/wait and harvests; the worker writes qs/pres. Slots are an AtomicLongArray
 * (volatile get/set), harvested 4 submits later, after the wait on that index and its present are both long done.
 */
public final class GpuTimeline {
   private GpuTimeline() {}

   static final int SLOTS = 16;
   // harvest index N at submit(N + LAG) head: submit(N+1) waited on N; with at most one frame in flight N+2's head is past N's
   // present (Polydium drains the worker before each hand-off); 4 leaves margin, 16 slots leave the ring far from wrapping
   static final int LAG = 4;

   private static final int F_IDX = 0, F_HANDOFF = 1, F_QS_START = 2, F_QS_END = 3, F_QS_OFF = 4, F_PRES_START = 5, F_PRES_END = 6,
      F_WAIT_START = 7, F_WAIT_END = 8, F_IN_MOVE = 9, F_IN_BUTTON = 10, F_IN_KEY = 11, F_IN_CONSUME = 12, F_FIELDS = 13;
   private static final AtomicLongArray SLOT = new AtomicLongArray(SLOTS * F_FIELDS);

   // metrics
   static final int M_WORKER_DELAY = 0, M_SUBMIT_CALL = 1, M_GPU_QUEUE = 2, M_GPU_SPAN = 3, M_HANDOFF_TO_GPU_END = 4, M_PRESENT_CALL = 5,
      M_PRESENT_AFTER_SUBMIT = 6, M_WAIT = 7, M_WAKE = 8, M_EARLY = 9, M_IN_AGE = 10, M_MOVE_VIS = 11, M_BUTTON_VIS = 12, M_KEY_VIS = 13,
      M_COUNT = 14;
   static final String[] M_NAMES = {"workerDelay", "submitCall", "gpuQueue", "gpuSpan", "handoffToGpuEnd", "presentCall", "presentAfterSubmit",
      "wait", "wake", "cpuEarly", "inputAge", "moveToVisible", "buttonToVisible", "keyToVisible"};
   public static final int IN_MOVE = 0, IN_BUTTON = 1, IN_KEY = 2;
   static final int C_ALL = 0, C_WAITED = 1, C_NOT_WAITED = 2, C_COUNT = 3;
   static final String[] C_NAMES = {"all", "waited", "notWaited"};
   static final int HB = DriverStats.HIST_BUCKETS;
   // per (class, metric): n, sum, neg, hist[HB]
   private static final int A_N = 0, A_SUM = 1, A_NEG = 2, A_HIST = 3, A_STRIDE = 3 + HB;
   static final int K_RECORDS = 0, K_NO_HANDOFF = 1, K_NO_SUBMIT = 2, K_NO_GPU = 3, K_UNCALIBRATED = 4, K_NO_PRESENT = 5, K_OFF_THREAD = 6,
      K_CAL_OK = 7, K_CAL_FAIL = 8, K_STALE_SLOT = 9, K_INPUTS = 10, K_INPUT_UNCAL = 11, K_COUNTERS = 12;
   public static final int ACC_LEN = K_COUNTERS + C_COUNT * M_COUNT * A_STRIDE;
   private static final long[] ACC = new long[ACC_LEN];

   static volatile boolean on;
   // the encoder's submit timeline semaphore (set on the render thread before any submit is timed)
   private static volatile long submitSemaphore = -1L;
   // index of the last vkQueueSubmit2 that signalled submitSemaphore: the present that follows belongs to it
   private static volatile long lastSubmitted = -1L;
   // the index the render thread is recording (set at submit() return): the frame an input consumed now belongs to
   private static long recording = -1L;
   // SDL_GetTicksNS -> nanoTime: offset from the tightest-bracketed pair (both clocks are QPC on Windows; the spread proves it)
   private static long sdlOffset, sdlBracket = Long.MAX_VALUE;
   private static long sdlOffsetMin = Long.MAX_VALUE, sdlOffsetMax = Long.MIN_VALUE;

   private static @Nullable GpuQueryPool pool;
   private static double nsPerTick = 1.0;
   private static boolean calSupported;
   private static String calState = "not started";
   private static String domains = "";
   // calibration: reference sample = the one with the tightest nanoTime bracket; rate = nanoTime per QPC tick over the baseline
   private static long refQpc, refNanoMid, refBracketNs = Long.MAX_VALUE;
   private static long firstQpc, firstNanoMid;
   private static double nsPerQpc = Double.NaN;
   private static long lastGpuTicks, lastQpc;
   private static long lastCalNs = Long.MIN_VALUE;
   private static long calMaxDevSum, calBracketSum;
   private static double nsPerQpcMin = Double.MAX_VALUE, nsPerQpcMax = 0.0;

   /** Session start (render thread): fresh ring, pool and calibration. */
   public static void start() {
      stop();
      for (int i = 0; i < SLOTS * F_FIELDS; i++) {
         SLOT.set(i, 0L);
      }
      for (int i = 0; i < SLOTS; i++) {
         SLOT.set(i * F_FIELDS + F_IDX, -1L);
      }
      java.util.Arrays.fill(ACC, 0L);
      refBracketNs = Long.MAX_VALUE;
      nsPerQpc = Double.NaN;
      nsPerQpcMin = Double.MAX_VALUE;
      nsPerQpcMax = 0.0;
      calMaxDevSum = 0L;
      calBracketSum = 0L;
      lastCalNs = Long.MIN_VALUE;
      lastSubmitted = -1L;
      recording = -1L;
      sdlBracket = Long.MAX_VALUE;
      sdlOffsetMin = Long.MAX_VALUE;
      sdlOffsetMax = Long.MIN_VALUE;
      calSupported = false;
      calState = "not started";
      try {
         GpuDevice device = RenderSystem.getDevice();
         float period = device.getDeviceInfo().timestampPeriod();
         if (!(period > 0.0f) || !Float.isFinite(period)) {
            calState = "no GPU timestamps (timestampPeriod " + period + ")";
            return;
         }
         nsPerTick = period;
         pool = device.createTimestampQueryPool(SLOTS * 2);
         on = true;
      } catch (Throwable t) {
         calState = "no query pool: " + t;
         Aeterna.LOG.warn("[GPUTL][START] failed {}", t.toString());
      }
   }

   public static void stop() {
      on = false;
      GpuQueryPool p = pool;
      pool = null;
      if (p != null) {
         try {
            p.close();
         } catch (Throwable ignored) {
         }
      }
   }

   /** The encoder's submit timeline semaphore handle, or -1 before the first timed submit (never a real VkSemaphore). */
   public static long submitSemaphore() {
      return on ? submitSemaphore : -1L;
   }

   private static int base(long idx) {
      return (int)(idx & (SLOTS - 1)) * F_FIELDS;
   }

   /** submit() head, render thread: N's end timestamp and hand-off time, then harvest N - LAG and recalibrate when due. */
   public static void onSubmitHead(VulkanCommandEncoder encoder, VkDevice vk, long semaphore, long idx) {
      GpuQueryPool p = pool;
      if (!on || p == null) {
         return;
      }
      submitSemaphore = semaphore;
      long now = System.nanoTime();
      harvest(p, idx - LAG);
      int b = base(idx);
      if (SLOT.get(b + F_IDX) != idx) {
         claim(b, idx);
      }
      SLOT.set(b + F_HANDOFF, now);
      try {
         encoder.writeTimestamp(p, (int)(idx & (SLOTS - 1)) * 2 + 1);
      } catch (Throwable ignored) {
      }
      if (now - lastCalNs >= io.github.aeterna.Tunables.profTimelineCalMs * 1_000_000L) {
         lastCalNs = now;
         calibrate(vk);
      }
   }

   /** submit() return, render thread: idx is the new current index; its command buffer starts with the begin timestamp. */
   public static void onSubmitReturn(VulkanCommandEncoder encoder, long idx) {
      GpuQueryPool p = pool;
      if (!on || p == null) {
         return;
      }
      claim(base(idx), idx);
      recording = idx;
      try {
         encoder.writeTimestamp(p, (int)(idx & (SLOTS - 1)) * 2);
      } catch (Throwable ignored) {
      }
   }

   private static void claim(int b, long idx) {
      if (SLOT.get(b + F_IDX) != idx && SLOT.get(b + F_IDX) >= 0L && SLOT.get(b + F_IDX) > idx - SLOTS + LAG) {
         // an index still waiting for its harvest is being overwritten: the ring wrapped (it must never)
         ACC[K_STALE_SLOT]++;
      }
      for (int f = 1; f < F_FIELDS; f++) {
         SLOT.set(b + f, 0L);
      }
      SLOT.set(b + F_IDX, idx);
   }

   /** vkQueueSubmit2 that signalled the encoder's semaphore with value idx (any thread). */
   public static void onQueueSubmit(long idx, long startNs, long endNs, boolean offThread) {
      if (!on) {
         return;
      }
      int b = base(idx);
      if (SLOT.get(b + F_IDX) == idx) {
         SLOT.set(b + F_QS_START, startNs);
         SLOT.set(b + F_QS_END, endNs);
         SLOT.set(b + F_QS_OFF, offThread ? 1L : 0L);
      }
      lastSubmitted = idx;
   }

   /** A present (Polydium worker, inline, or vanilla): belongs to the last submitted frame. */
   public static void onPresent(long startNs, long endNs) {
      long idx = lastSubmitted;
      if (!on || idx < 0L) {
         return;
      }
      int b = base(idx);
      if (SLOT.get(b + F_IDX) == idx && SLOT.get(b + F_PRES_START) == 0L) {
         SLOT.set(b + F_PRES_START, startNs);
         SLOT.set(b + F_PRES_END, endNs);
      }
   }

   /** An input event handled now (render thread, SDLEventHandler); sdlTimestampNs = the event's SDL_GetTicksNS stamp. */
   public static void onInput(int kind, long sdlTimestampNs) {
      long idx = recording;
      if (!on || idx < 0L) {
         return;
      }
      long now = System.nanoTime();
      ACC[K_INPUTS]++;
      if (sdlBracket == Long.MAX_VALUE) {
         ACC[K_INPUT_UNCAL]++;
         return;
      }
      int b = base(idx);
      if (SLOT.get(b + F_IDX) != idx) {
         return;
      }
      long ev = sdlTimestampNs + sdlOffset;
      int f = kind == IN_MOVE ? F_IN_MOVE : kind == IN_BUTTON ? F_IN_BUTTON : F_IN_KEY;
      long cur = SLOT.get(b + f);
      if (cur == 0L || ev < cur) {
         SLOT.set(b + f, ev);
      }
      if (SLOT.get(b + F_IN_CONSUME) == 0L) {
         SLOT.set(b + F_IN_CONSUME, now);
      }
   }

   /** One SDL_GetTicksNS read between nanoTime n0 and n1. */
   static void sdlSample(long n0, long n1, long sdl) {
      long bracket = n1 - n0;
      long off = n0 + bracket / 2 - sdl;
      sdlOffsetMin = Math.min(sdlOffsetMin, off);
      sdlOffsetMax = Math.max(sdlOffsetMax, off);
      if (bracket < sdlBracket) {
         sdlBracket = bracket;
         sdlOffset = off;
      }
   }

   /** Render thread's real vkWaitSemaphores on idx inside submit(idx + 1). */
   public static void onWait(long idx, long startNs, long endNs) {
      if (!on) {
         return;
      }
      int b = base(idx);
      if (SLOT.get(b + F_IDX) == idx) {
         SLOT.set(b + F_WAIT_START, startNs);
         SLOT.set(b + F_WAIT_END, endNs);
      }
   }

   private static void harvest(GpuQueryPool p, long idx) {
      if (idx < 0L) {
         return;
      }
      int b = base(idx);
      if (SLOT.get(b + F_IDX) != idx) {
         return;
      }
      SLOT.set(b + F_IDX, -1L);
      ACC[K_RECORDS]++;
      long handoff = SLOT.get(b + F_HANDOFF);
      long qs0 = SLOT.get(b + F_QS_START);
      long qs1 = SLOT.get(b + F_QS_END);
      long pr0 = SLOT.get(b + F_PRES_START);
      long pr1 = SLOT.get(b + F_PRES_END);
      long w0 = SLOT.get(b + F_WAIT_START);
      long w1 = SLOT.get(b + F_WAIT_END);
      if (SLOT.get(b + F_QS_OFF) != 0L) {
         ACC[K_OFF_THREAD]++;
      }
      int q = (int)(idx & (SLOTS - 1)) * 2;
      long g0 = -1L;
      long g1 = -1L;
      try {
         OptionalLong a = p.getValue(q);
         OptionalLong z = p.getValue(q + 1);
         if (a.isPresent() && z.isPresent() && z.getAsLong() >= a.getAsLong()) {
            g0 = a.getAsLong();
            g1 = z.getAsLong();
         }
      } catch (Throwable ignored) {
      }
      record(handoff, qs0, qs1, pr0, pr1, w0, w1, g0, g1, SLOT.get(b + F_IN_MOVE), SLOT.get(b + F_IN_BUTTON), SLOT.get(b + F_IN_KEY),
         SLOT.get(b + F_IN_CONSUME));
   }

   /** One harvested frame (pure apart from ACC): g0/g1 raw GPU ticks, -1 = unavailable; 0 = event not seen. */
   static void record(long handoff, long qs0, long qs1, long pr0, long pr1, long w0, long w1, long g0, long g1) {
      record(handoff, qs0, qs1, pr0, pr1, w0, w1, g0, g1, 0L, 0L, 0L, 0L);
   }

   /** inMove/inButton/inKey: earliest event of that kind consumed by this frame (nanoTime), 0 = none; inConsume = first consume. */
   static void record(long handoff, long qs0, long qs1, long pr0, long pr1, long w0, long w1, long g0, long g1, long inMove, long inButton,
      long inKey, long inConsume) {
      if (handoff == 0L) {
         ACC[K_NO_HANDOFF]++;
         return;
      }
      if (qs1 == 0L) {
         ACC[K_NO_SUBMIT]++;
         return;
      }
      boolean waited = w1 != 0L;
      add(waited, M_WORKER_DELAY, qs0 - handoff);
      add(waited, M_SUBMIT_CALL, qs1 - qs0);
      if (pr1 != 0L) {
         add(waited, M_PRESENT_CALL, pr1 - pr0);
         add(waited, M_PRESENT_AFTER_SUBMIT, pr0 - qs1);
      } else {
         ACC[K_NO_PRESENT]++;
      }
      if (waited) {
         add(true, M_WAIT, w1 - w0);
      }
      if (g0 < 0L) {
         ACC[K_NO_GPU]++;
         return;
      }
      add(waited, M_GPU_SPAN, Math.round((g1 - g0) * nsPerTick));
      if (Double.isNaN(nsPerQpc)) {
         ACC[K_UNCALIBRATED]++;
         return;
      }
      long gb = toNanos(g0);
      long ge = toNanos(g1);
      add(waited, M_GPU_QUEUE, gb - qs1);
      add(waited, M_HANDOFF_TO_GPU_END, ge - handoff);
      if (waited) {
         add(true, M_WAKE, w1 - ge);
         add(true, M_EARLY, ge - w0);
      }
      long visible = Math.max(ge, pr1);
      long first = Long.MAX_VALUE;
      if (inMove != 0L) {
         add(waited, M_MOVE_VIS, visible - inMove);
         first = inMove;
      }
      if (inButton != 0L) {
         add(waited, M_BUTTON_VIS, visible - inButton);
         first = Math.min(first, inButton);
      }
      if (inKey != 0L) {
         add(waited, M_KEY_VIS, visible - inKey);
         first = Math.min(first, inKey);
      }
      if (first != Long.MAX_VALUE && inConsume != 0L) {
         add(waited, M_IN_AGE, inConsume - first);
      }
   }

   // GPU ticks -> nanoTime through the latest calibration sample, placed on the reference's nanoTime by the QPC rate
   private static long toNanos(long gpuTicks) {
      double sampleNano = refNanoMid + (lastQpc - refQpc) * nsPerQpc;
      return Math.round(sampleNano + (gpuTicks - lastGpuTicks) * nsPerTick);
   }

   private static void add(boolean waited, int m, long ns) {
      put(C_ALL, m, ns);
      put(waited ? C_WAITED : C_NOT_WAITED, m, ns);
   }

   private static void put(int c, int m, long ns) {
      int o = K_COUNTERS + (c * M_COUNT + m) * A_STRIDE;
      ACC[o + A_N]++;
      ACC[o + A_SUM] += ns;
      if (ns < 0L) {
         ACC[o + A_NEG]++;
      }
      ACC[o + A_HIST + DriverStats.histBucket(Math.max(0L, ns))]++;
   }

   // VK_EXT_calibrated_timestamps with DEVICE + QUERY_PERFORMANCE_COUNTER. Vanilla's getTimestampCalibrationOffset asks for
   // CLOCK_MONOTONIC (domain 1), which Windows drivers do not offer, and does not check the result, so it is not used.
   private static void calibrate(VkDevice vk) {
      try {
         long s0 = System.nanoTime();
         long sdl = org.lwjgl.sdl.SDLTimer.SDL_GetTicksNS();
         long s1 = System.nanoTime();
         sdlSample(s0, s1, sdl);
      } catch (Throwable t) {
         calState = "SDL clock read failed: " + t;
      }
      try (MemoryStack stack = MemoryStack.stackPush()) {
         if (!calSupported) {
            if (!vk.getCapabilities().VK_EXT_calibrated_timestamps) {
               calState = "VK_EXT_calibrated_timestamps not enabled on the device";
               return;
            }
            VkPhysicalDevice pd = vk.getPhysicalDevice();
            IntBuffer n = stack.mallocInt(1);
            EXTCalibratedTimestamps.vkGetPhysicalDeviceCalibrateableTimeDomainsEXT(pd, n, null);
            IntBuffer d = stack.mallocInt(n.get(0));
            EXTCalibratedTimestamps.vkGetPhysicalDeviceCalibrateableTimeDomainsEXT(pd, n, d);
            StringBuilder sb = new StringBuilder();
            boolean dev = false;
            boolean qpc = false;
            for (int i = 0; i < n.get(0); i++) {
               int v = d.get(i);
               sb.append(i > 0 ? "," : "").append(v);
               dev |= v == EXTCalibratedTimestamps.VK_TIME_DOMAIN_DEVICE_EXT;
               qpc |= v == EXTCalibratedTimestamps.VK_TIME_DOMAIN_QUERY_PERFORMANCE_COUNTER_EXT;
            }
            domains = sb.toString();
            if (!dev || !qpc) {
               calState = "time domains " + domains + " lack DEVICE(0) or QUERY_PERFORMANCE_COUNTER(3)";
               return;
            }
            calSupported = true;
         }
         VkCalibratedTimestampInfoEXT.Buffer info = VkCalibratedTimestampInfoEXT.calloc(2, stack);
         info.get(0).sType$Default().timeDomain(EXTCalibratedTimestamps.VK_TIME_DOMAIN_DEVICE_EXT);
         info.get(1).sType$Default().timeDomain(EXTCalibratedTimestamps.VK_TIME_DOMAIN_QUERY_PERFORMANCE_COUNTER_EXT);
         LongBuffer ts = stack.mallocLong(2);
         LongBuffer dev = stack.mallocLong(1);
         long n0 = System.nanoTime();
         int r = EXTCalibratedTimestamps.vkGetCalibratedTimestampsEXT(vk, info, ts, dev);
         long n1 = System.nanoTime();
         if (r != 0) {
            ACC[K_CAL_FAIL]++;
            calState = "vkGetCalibratedTimestampsEXT returned " + r;
            return;
         }
         calSample(n0, n1, ts.get(0), ts.get(1), dev.get(0));
      } catch (Throwable t) {
         ACC[K_CAL_FAIL]++;
         calState = "calibration failed: " + t;
      }
   }

   /** One calibrated pair read between nanoTime n0 and n1 (pure apart from the calibration state). */
   static void calSample(long n0, long n1, long gpu, long qpc, long maxDeviation) {
      ACC[K_CAL_OK]++;
      long mid = n0 + (n1 - n0) / 2;
      long bracket = n1 - n0;
      calMaxDevSum += maxDeviation;
      calBracketSum += bracket;
      if (ACC[K_CAL_OK] == 1L) {
         firstQpc = qpc;
         firstNanoMid = mid;
      } else if (mid - firstNanoMid >= io.github.aeterna.Tunables.profTimelineBaselineMs * 1_000_000L && qpc > firstQpc) {
         double rate = (mid - firstNanoMid) / (double)(qpc - firstQpc);
         nsPerQpc = rate;
         nsPerQpcMin = Math.min(nsPerQpcMin, rate);
         nsPerQpcMax = Math.max(nsPerQpcMax, rate);
      }
      if (bracket < refBracketNs) {
         refBracketNs = bracket;
         refQpc = qpc;
         refNanoMid = mid;
      }
      lastGpuTicks = gpu;
      lastQpc = qpc;
      calState = Double.isNaN(nsPerQpc) ? "calibrating (baseline under Prof Timeline Baseline)" : "ok";
   }

   /** Tests: clean accumulators and calibration, GPU tick length nsPerTickArg. */
   static void resetForTest(double nsPerTickArg) {
      java.util.Arrays.fill(ACC, 0L);
      sdlBracket = Long.MAX_VALUE;
      sdlOffsetMin = Long.MAX_VALUE;
      sdlOffsetMax = Long.MIN_VALUE;
      refBracketNs = Long.MAX_VALUE;
      nsPerQpc = Double.NaN;
      nsPerQpcMin = Double.MAX_VALUE;
      nsPerQpcMax = 0.0;
      calMaxDevSum = 0L;
      calBracketSum = 0L;
      nsPerTick = nsPerTickArg;
   }

   static long sdlToNanosForTest(long sdlNs) {
      return sdlNs + sdlOffset;
   }

   static void onInputForTest(int kind, long sdlNs) {
      onInput(kind, sdlNs);
   }

   static long toNanosForTest(long gpuTicks) {
      return toNanos(gpuTicks);
   }

   public static void snapshot(long[] out) {
      System.arraycopy(ACC, 0, out, 0, ACC_LEN);
   }

   static double avgUs(long[] n, long[] f, int c, int m) {
      int o = K_COUNTERS + (c * M_COUNT + m) * A_STRIDE;
      long cnt = n[o + A_N] - f[o + A_N];
      return cnt <= 0L ? Double.NaN : (n[o + A_SUM] - f[o + A_SUM]) / (double)cnt / 1e3;
   }

   /** Per-second window fields (avg microseconds, waited share). */
   public static String windowJson(long[] n, long[] f) {
      long rec = n[K_RECORDS] - f[K_RECORDS];
      int ow = K_COUNTERS + (C_WAITED * M_COUNT + M_WAIT) * A_STRIDE;
      long waited = n[ow + A_N] - f[ow + A_N];
      StringBuilder sb = new StringBuilder(256).append("{\"frames\":").append(rec).append(",\"waitedPct\":").append(num(rec > 0 ? 100.0 * waited / rec : Double.NaN));
      for (int m = 0; m < M_COUNT; m++) {
         sb.append(",\"").append(M_NAMES[m]).append("Us\":").append(num(avgUs(n, f, C_ALL, m)));
      }
      return sb.append('}').toString();
   }

   public static String toJson(long[] n, long[] f) {
      StringBuilder sb = new StringBuilder(4096);
      long cal = n[K_CAL_OK] - f[K_CAL_OK];
      sb.append("{\"calibration\":{\"state\":\"").append(AbAnalysis.esc(calState)).append("\",\"domains\":\"").append(domains)
         .append("\",\"samples\":").append(cal).append(",\"failures\":").append(n[K_CAL_FAIL] - f[K_CAL_FAIL])
         .append(",\"refBracketUs\":").append(num(refBracketNs == Long.MAX_VALUE ? Double.NaN : refBracketNs / 1e3))
         .append(",\"avgBracketUs\":").append(num(cal > 0 ? calBracketSum / 1e3 / cal : Double.NaN))
         .append(",\"avgMaxDeviationUs\":").append(num(cal > 0 ? calMaxDevSum / 1e3 / cal : Double.NaN))
         .append(",\"nsPerQpcTick\":").append(num(nsPerQpc))
         .append(",\"nsPerQpcSpreadPpm\":").append(num(nsPerQpcMax > 0.0 ? (nsPerQpcMax - nsPerQpcMin) / nsPerQpcMax * 1e6 : Double.NaN))
         .append(",\"gpuNsPerTick\":").append(num(nsPerTick))
         .append(",\"sdlBracketUs\":").append(num(sdlBracket == Long.MAX_VALUE ? Double.NaN : sdlBracket / 1e3))
         .append(",\"sdlOffsetSpreadUs\":").append(num(sdlOffsetMax >= sdlOffsetMin ? (sdlOffsetMax - sdlOffsetMin) / 1e3 : Double.NaN)).append("}");
      String[] kn = {"records", "noHandoff", "noSubmit", "noGpu", "uncalibrated", "noPresent", "offThreadSubmits", "calOk", "calFail", "staleSlots", "inputs", "inputsBeforeSdlClock"};
      for (int k = 0; k < K_COUNTERS; k++) {
         sb.append(",\"").append(kn[k]).append("\":").append(n[k] - f[k]);
      }
      sb.append(",\"histLabels\":[\"<8us\",\"<16us\",\"<32us\",\"<64us\",\"<128us\",\"<256us\",\"<512us\",\"<1ms\",\"<2ms\",\">=2ms\"]");
      for (int c = 0; c < C_COUNT; c++) {
         sb.append(",\"").append(C_NAMES[c]).append("\":{");
         for (int m = 0; m < M_COUNT; m++) {
            int o = K_COUNTERS + (c * M_COUNT + m) * A_STRIDE;
            long cnt = n[o + A_N] - f[o + A_N];
            sb.append(m > 0 ? "," : "").append('"').append(M_NAMES[m]).append("\":{\"n\":").append(cnt).append(",\"avgUs\":")
               .append(num(avgUs(n, f, c, m))).append(",\"negative\":").append(n[o + A_NEG] - f[o + A_NEG]).append(",\"hist\":[");
            for (int h = 0; h < HB; h++) {
               sb.append(h > 0 ? "," : "").append(n[o + A_HIST + h] - f[o + A_HIST + h]);
            }
            sb.append("]}");
         }
         sb.append('}');
      }
      sb.append(",\"definitions\":\"").append(AbAnalysis.esc(DEFINITIONS)).append("\"}");
      return sb.toString();
   }

   static final String DEFINITIONS = "Per frame N, all on System.nanoTime: handoff = render thread enters VulkanCommandEncoder.submit; qs = the"
      + " vkQueueSubmit2 that signals N (often on Polydium's present worker: offThreadSubmits); pres = the present after it; gpuBegin/End = GPU"
      + " timestamps (ALL_COMMANDS) at the top and bottom of N's main command buffer, mapped through VK_EXT_calibrated_timestamps"
      + " (DEVICE + QUERY_PERFORMANCE_COUNTER; reference = tightest-bracketed sample, QPC rate measured over >= 1 s); wait = the render"
      + " thread's real vkWaitSemaphores on N inside submit(N+1). workerDelay = qsStart - handoff (worker still busy, e.g. presenting"
      + " N-1); submitCall = qsEnd - qsStart; gpuQueue = gpuBegin - qsEnd (GPU had not started N yet: earlier work or queue latency);"
      + " gpuSpan = gpuEnd - gpuBegin; handoffToGpuEnd = gpuEnd - handoff; presentCall = present duration; presentAfterSubmit = presStart -"
      + " qsEnd; wait = waitEnd - waitStart; wake = waitEnd - gpuEnd (fence signal + thread wake after the GPU finished); cpuEarly ="
      + " gpuEnd - waitStart (how far ahead the CPU was). waited / notWaited split frames by whether the render thread really waited on"
      + " them. inputAge = first consume in the frame - earliest SDL event stamp it consumed (SDL_GetTicksNS mapped to nanoTime by the"
      + " tightest-bracketed pair: sdlBracketUs; sdlOffsetSpreadUs = the offset's spread over the session, bracket noise if both clocks"
      + " are QPC); moveToVisible / buttonToVisible / keyToVisible = max(gpuEnd, presentEnd) of the consuming frame - the earliest event of"
      + " that kind (mouse motion, button press, key press without repeats): the first frame that could show it, a lower bound for"
      + " responses vanilla applies on a later tick. negative counts values below 0 (clock mapping error bound: refBracketUs). Precision: refBracketUs plus avgMaxDeviationUs.";

   private static String num(double v) {
      return Double.isFinite(v) ? String.format(Locale.ROOT, "%.3f", v) : "null";
   }
}
