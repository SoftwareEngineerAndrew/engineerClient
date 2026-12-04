package io.github.aeterna;

import java.util.Arrays;

/**
 * Zero-allocation rolling frame-time tracker for average, 1% low, and 0.1% low FPS.
 *
 * <p>Uses fixed-size primitive ring buffers so {@link #recordFrame()} and {@link #updateIfDue()}
 * perform zero heap allocations. Threading: render thread only.
 */
public final class FrameStats {
   private static final int CAPACITY = 8192;
   private static final int MASK = CAPACITY - 1;
   private static final long WINDOW_NS = 5_000_000_000L;
   private static final long RECOMPUTE_INTERVAL_NS = 250_000_000L;
   private static final long MAX_VALID_FRAME_NS = 5_000_000_000L;

   public static volatile boolean trackingActive = false;

   private static final long[] frameDurations = new long[CAPACITY];
   private static final long[] frameTimes = new long[CAPACITY];
   private static final long[] scratch = new long[CAPACITY];
   private static int head = 0;
   private static int count = 0;
   private static long lastFrameNs = 0L;
   private static long lastComputeNs = 0L;
   private static int cachedLow1Fps = 0;
   private static int cachedLow01Fps = 0;
   private static int cachedAvgFps = 0;

   private FrameStats() {
   }

   public static void recordFrame() {
      if (!trackingActive) {
         lastFrameNs = 0L;
         return;
      }
      recordFrameAt(System.nanoTime());
   }

   public static void recordFrameAt(long nowNs) {
      if (lastFrameNs != 0L) {
         long dt = nowNs - lastFrameNs;
         if (dt > 0L && dt <= MAX_VALID_FRAME_NS) {
            frameDurations[head] = dt;
            frameTimes[head] = nowNs;
            head = (head + 1) & MASK;
            if (count < CAPACITY) {
               count++;
            }
         }
      }
      lastFrameNs = nowNs;
   }

   public static void clear() {
      head = 0;
      count = 0;
      lastFrameNs = 0L;
      lastComputeNs = 0L;
      cachedLow1Fps = 0;
      cachedLow01Fps = 0;
      cachedAvgFps = 0;
   }

   public static void updateIfDue() {
      updateIfDue(System.nanoTime());
   }

   public static void updateIfDue(long nowNs) {
      if (lastComputeNs != 0L && nowNs - lastComputeNs < RECOMPUTE_INTERVAL_NS) {
         return;
      }
      recompute(nowNs);
   }

   public static void recompute(long nowNs) {
      lastComputeNs = nowNs;
      if (count == 0) {
         cachedAvgFps = 0;
         cachedLow1Fps = 0;
         cachedLow01Fps = 0;
         return;
      }

      int n = 0;
      long totalNs = 0L;
      int idx = (head - 1) & MASK;
      for (int i = 0; i < count; i++) {
         long t = frameTimes[idx];
         if (nowNs - t > WINDOW_NS) {
            break;
         }
         totalNs += frameDurations[idx];
         n++;
         idx = (idx - 1) & MASK;
      }

      if (n == 0 || totalNs <= 0L) {
         cachedAvgFps = 0;
         cachedLow1Fps = 0;
         cachedLow01Fps = 0;
         return;
      }

      cachedAvgFps = (int) Math.round(1_000_000_000.0 * n / totalNs);

      int k1 = Math.max(1, (int) Math.ceil(n * 0.01));
      int k01 = Math.max(1, (int) Math.ceil(n * 0.001));

      // O(N) top-K min-heap of the k1 slowest frames (avoids sorting all N ~3,700+ frames).
      int filled = 0;
      idx = (head - 1) & MASK;
      for (int i = 0; i < n; i++) {
         long dt = frameDurations[idx];
         if (filled < k1) {
            scratch[filled++] = dt;
            if (filled == k1) {
               for (int j = (k1 >>> 1) - 1; j >= 0; j--) {
                  siftDown(scratch, j, k1);
               }
            }
         } else if (dt > scratch[0]) {
            scratch[0] = dt;
            siftDown(scratch, 0, k1);
         }
         idx = (idx - 1) & MASK;
      }

      Arrays.sort(scratch, 0, k1);

      long sum1 = 0L;
      for (int i = 0; i < k1; i++) {
         sum1 += scratch[i];
      }
      double mean1 = (double) sum1 / k1;
      cachedLow1Fps = mean1 > 0.0 ? (int) Math.round(1_000_000_000.0 / mean1) : 0;

      long sum01 = 0L;
      for (int i = k1 - k01; i < k1; i++) {
         sum01 += scratch[i];
      }
      double mean01 = (double) sum01 / k01;
      cachedLow01Fps = mean01 > 0.0 ? (int) Math.round(1_000_000_000.0 / mean01) : 0;
   }

   private static void siftDown(long[] heap, int i, int size) {
      long x = heap[i];
      int half = size >>> 1;
      while (i < half) {
         int child = (i << 1) + 1;
         long c = heap[child];
         int right = child + 1;
         if (right < size && heap[right] < c) {
            child = right;
            c = heap[right];
         }
         if (x <= c) {
            break;
         }
         heap[i] = c;
         i = child;
      }
      heap[i] = x;
   }

   public static int getAvgFps() {
      return cachedAvgFps;
   }

   public static int getLow1Fps() {
      return cachedLow1Fps;
   }

   public static int getLow01Fps() {
      return cachedLow01Fps;
   }
}
