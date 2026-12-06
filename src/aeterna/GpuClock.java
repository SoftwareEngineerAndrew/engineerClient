package io.github.aeterna;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import java.util.OptionalLong;
import java.util.function.LongConsumer;
import org.jspecify.annotations.Nullable;

// GPU time per frame and per pass via timestamp queries; read by Frame Watch (G lines) and Record Performance (gpu). Render thread only.
// Marks go into the command stream in call order (Vulkan records draws straight into the frame's command buffer, GL in order),
// so the time from one mark to the next belongs to the first mark's label. Readback never waits: a slot is reused once its last stamp is back.
public final class GpuClock {
   public static final int OTHER = 0;
   public static final int WORLD = 1;
   public static final int TERRAIN = 2;
   public static final int ENTITIES = 3;
   public static final int TRANSLUCENT = 4;
   public static final int CLOUDS = 5;
   public static final int WEATHER = 6;
   public static final int OUTLINE = 7;
   public static final int HIGHLIGHT = 8;
   public static final int HAND = 9;
   public static final int POST = 10;
   public static final int HUD = 11;
   public static final String[] NAMES = {
      "other", "world", "terrain", "entities", "translucent", "clouds", "weather", "outline", "highlight", "hand", "post", "hud"
   };
   public static final int LABELS = NAMES.length;

   // frames the GPU may trail the CPU before a frame goes untimed; swapchains keep 2-3 in flight
   static final int SLOTS = 8;
   // ~20 marks a frame; the last index is kept for the end stamp
   static final int MARKS = 64;
   private static final long MAX_FRAME_NS = 1_000_000_000L;

   interface Device {
      GpuQueryPool create(int size);

      void stamp(GpuQueryPool pool, int index);

      float period();
   }

   static Device device = new Device() {
      @Override
      public GpuQueryPool create(int size) {
         return RenderSystem.getDevice().createTimestampQueryPool(size);
      }

      @Override
      public void stamp(GpuQueryPool pool, int index) {
         RenderSystem.getDevice().createCommandEncoder().writeTimestamp(pool, index);
      }

      @Override
      public float period() {
         float p = RenderSystem.getDevice().getDeviceInfo().timestampPeriod();
         return p > 0.0F ? p : 1.0F;
      }
   };

   public static volatile @Nullable LongConsumer totals;

   private static @Nullable GpuQueryPool pool;
   private static boolean failed;
   private static float period = 1.0F;
   private static final long[] frameOf = new long[SLOTS];
   private static final long[] beganNs = new long[SLOTS];
   private static final int[] count = new int[SLOTS];
   private static final boolean[] pending = new boolean[SLOTS];
   private static final boolean[] overflow = new boolean[SLOTS];
   private static final byte[] labels = new byte[SLOTS * MARKS];
   private static final long[] stamps = new long[MARKS];
   private static final long[] split = new long[LABELS];
   private static int next;
   private static int open = -1;
   private static boolean detail;
   private static int current = OTHER;
   private static int saved = OTHER;

   public static volatile long untimed;
   public static volatile long overflowed;
   public static volatile long lost;

   private GpuClock() {
   }

   public static boolean failed() {
      return failed;
   }

   public static void frameBegin() {
      if (open >= 0) {
         close();
      }
      boolean watch = FrameWatch.running();
      LongConsumer sink = totals;
      if (!watch && sink == null || !ready()) {
         return;
      }
      poll(watch, sink);
      if (pending[next]) {
         untimed++;
         return;
      }
      open = next;
      count[open] = 0;
      overflow[open] = false;
      frameOf[open] = FrameWatch.frameIndex();
      beganNs[open] = System.nanoTime();
      detail = watch;
      saved = OTHER;
      stamp(OTHER);
   }

   public static void mark(int label) {
      if (open >= 0 && detail) {
         stamp(label);
      }
   }

   // nested pass (post chain inside the HUD's menu blur): time after it goes back to the label it interrupted
   public static void enter(int label) {
      if (open >= 0 && detail) {
         saved = current;
         stamp(label);
      }
   }

   public static void exit() {
      if (open >= 0 && detail) {
         stamp(saved);
      }
   }

   public static void frameEnd() {
      if (open >= 0) {
         stamp(-1);
         close();
      }
   }

   private static boolean ready() {
      if (pool != null) {
         return true;
      }
      if (failed) {
         return false;
      }
      try {
         pool = device.create(SLOTS * MARKS);
         period = device.period();
         return true;
      } catch (RuntimeException e) {
         failed = true;
         Aeterna.LOG.warn("GPU timestamps unavailable: {}", e.toString());
         return false;
      }
   }

   private static void stamp(int label) {
      int i = count[open];
      if (i >= MARKS - (label < 0 ? 0 : 1)) {
         overflow[open] = true;
         return;
      }
      try {
         device.stamp(pool, open * MARKS + i);
      } catch (RuntimeException e) {
         failed = true;
         Aeterna.LOG.warn("GPU timestamps unavailable: {}", e.toString());
         open = -1;
         return;
      }
      labels[open * MARKS + i] = (byte)label;
      count[open] = i + 1;
      if (label >= 0) {
         current = label;
      }
   }

   private static void close() {
      if (overflow[open]) {
         overflowed++;
      }
      pending[open] = count[open] > 0;
      next = (open + 1) % SLOTS;
      open = -1;
   }

   private static void poll(boolean watch, @Nullable LongConsumer sink) {
      GpuQueryPool p = pool;
      for (int k = 0; k < SLOTS; k++) {
         int s = (next + k) % SLOTS;
         if (!pending[s]) {
            continue;
         }
         int n = count[s];
         int base = s * MARKS;
         if (p.getValue(base + n - 1).isEmpty()) {
            break;
         }
         pending[s] = false;
         OptionalLong[] values = p.getValues(base, n);
         boolean whole = true;
         for (int i = 0; i < n; i++) {
            if (values[i].isEmpty()) {
               whole = false;
               break;
            }
            stamps[i] = values[i].getAsLong();
         }
         long total = whole ? split(stamps, labels, base, n, period, split) : -1L;
         if (total < 0L || total > MAX_FRAME_NS) {
            lost++;
            continue;
         }
         if (sink != null) {
            sink.accept(total);
         }
         if (watch) {
            FrameWatch.gpuFrame(frameOf[s], beganNs[s], total, split);
         }
      }
   }

   // stamps[0..n) in GPU ticks, labels[off + i] opens segment i; fills out with ns per label; -1 if time ran backwards
   static long split(long[] stamps, byte[] labels, int off, int n, float period, long[] out) {
      java.util.Arrays.fill(out, 0L);
      for (int i = 0; i + 1 < n; i++) {
         long ticks = stamps[i + 1] - stamps[i];
         if (ticks < 0L) {
            return -1L;
         }
         int label = labels[off + i];
         out[label < 0 ? OTHER : label] += (long)(ticks * (double)period);
      }
      return n < 2 ? 0L : (long)((stamps[n - 1] - stamps[0]) * (double)period);
   }

   static void reset() {
      pool = null;
      failed = false;
      next = 0;
      open = -1;
      java.util.Arrays.fill(pending, false);
      untimed = 0L;
      overflowed = 0L;
      lost = 0L;
   }
}
