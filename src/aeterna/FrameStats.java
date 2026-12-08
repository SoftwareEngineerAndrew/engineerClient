package io.github.aeterna;

import java.util.Arrays;

// Rolling avg / 1% / 0.1% low FPS; primitive rings, zero alloc in recordFrame/updateIfDue; render thread only.
public final class FrameStats {
   private static final int CAPACITY = 8192, MASK = CAPACITY - 1;
   private static final long WINDOW_NS = 5_000_000_000L;
   public static volatile boolean trackingActive = false;
   private static final long[] frameDurations = new long[CAPACITY], frameTimes = new long[CAPACITY], scratch = new long[CAPACITY];
   private static int head, count, cachedLow1Fps, cachedLow01Fps, cachedAvgFps;
   private static long lastFrameNs, lastComputeNs;

   private FrameStats() {}
   public static void recordFrame() { if (!trackingActive) lastFrameNs = 0L; else recordFrameAt(System.nanoTime()); }

   public static void recordFrameAt(long nowNs) {
      if (lastFrameNs != 0L) {
         long dt = nowNs - lastFrameNs;
         if (dt > 0L && dt <= WINDOW_NS) { frameDurations[head] = dt; frameTimes[head] = nowNs; head = (head + 1) & MASK; if (count < CAPACITY) count++; }
      }
      lastFrameNs = nowNs;
   }

   public static void clear() { head = count = cachedLow1Fps = cachedLow01Fps = cachedAvgFps = 0; lastFrameNs = lastComputeNs = 0L; }
   public static void updateIfDue() { updateIfDue(System.nanoTime()); }
   public static void updateIfDue(long nowNs) { if (lastComputeNs == 0L || nowNs - lastComputeNs >= 250_000_000L) recompute(nowNs); }

   public static void recompute(long nowNs) {
      lastComputeNs = nowNs;
      int n = 0; long totalNs = 0L;
      for (int i = 0, idx = (head - 1) & MASK; i < count && nowNs - frameTimes[idx] <= WINDOW_NS; i++, idx = (idx - 1) & MASK) { totalNs += frameDurations[idx]; n++; }
      if (n == 0 || totalNs <= 0L) { cachedAvgFps = cachedLow1Fps = cachedLow01Fps = 0; return; }
      cachedAvgFps = (int) Math.round(1_000_000_000.0 * n / totalNs);
      int k1 = Math.max(1, (int) Math.ceil(n * 0.01)), k01 = Math.max(1, (int) Math.ceil(n * 0.001)), filled = 0;
      // O(N) top-K min-heap of k1 slowest frames; avoids sorting all N.
      for (int i = 0, idx = (head - 1) & MASK; i < n; i++, idx = (idx - 1) & MASK) {
         long dt = frameDurations[idx];
         if (filled < k1) {
            scratch[filled++] = dt;
            if (filled == k1) for (int j = (k1 >>> 1) - 1; j >= 0; j--) siftDown(scratch, j, k1);
         } else if (dt > scratch[0]) { scratch[0] = dt; siftDown(scratch, 0, k1); }
      }
      Arrays.sort(scratch, 0, k1);
      cachedLow1Fps = fpsFromRange(0, k1);
      cachedLow01Fps = fpsFromRange(k1 - k01, k1);
   }

   private static int fpsFromRange(int from, int to) {
      long sum = 0L;
      for (int i = from; i < to; i++) sum += scratch[i];
      double mean = (double) sum / (to - from);
      return mean > 0.0 ? (int) Math.round(1_000_000_000.0 / mean) : 0;
   }

   private static void siftDown(long[] heap, int i, int size) {
      long x = heap[i]; int half = size >>> 1;
      while (i < half) {
         int child = (i << 1) + 1, right = child + 1; long c = heap[child];
         if (right < size && heap[right] < c) c = heap[child = right];
         if (x <= c) break;
         heap[i] = c; i = child;
      }
      heap[i] = x;
   }

   public static int getAvgFps() { return cachedAvgFps; }
   public static int getLow1Fps() { return cachedLow1Fps; }
   public static int getLow01Fps() { return cachedLow01Fps; }
}
