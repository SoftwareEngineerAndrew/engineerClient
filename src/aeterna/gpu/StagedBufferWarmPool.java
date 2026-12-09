package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import io.github.aeterna.gui.HudWaveStats;
import java.util.Arrays;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Per-pool warm buffer cache for vanilla's {@code StagedVertexBuffer$GpuBufferPool}.
 *
 * <p>Polydium evicts idle buffers after 60 render frames (~15-30 ms at 2000-3800 FPS), causing continuous 256 KiB VMA
 * buffer recreation churn. Draining recycled buffers here keeps them out of that eviction.
 *
 * <p>Peak-demand mode (default, Render Engine &gt; HUD Engine &gt; Warm Pool Peak Retention): no TTL, no count/byte caps.
 * A buffer is only ever created on a miss, i.e. when the pool's concurrent demand exceeds every buffer it already owns,
 * so keeping every returned buffer makes the pool exactly the session's recorded high-water mark of concurrent demand
 * per size class (vanilla rounds every request to a 256 KiB multiple). After that, no pattern of idle gaps re-creates
 * buffers. Peaks per size class are recorded for the debug overlay and the prof summary.
 *
 * <p>Legacy mode (toggle off): the previous guessed caps (16 buffers / 16 MiB) and 10 s wall-clock idle TTL.
 */
public final class StagedBufferWarmPool {
   public static final int MAX_BUFFERS = 16;
   public static final long MAX_BYTES = 16L * 1024L * 1024L;
   public static final long IDLE_TTL_NS = 10_000_000_000L;
   // vanilla StagedVertexBuffer$GpuBufferPool.BUFFER_SIZE_INCREMENT: every request is rounded up to a multiple of this
   public static final long SIZE_CLASS_BYTES = 262_144L;
   private static final int CLASS_SLOTS = 64;

   // Global eviction counters for /aeterna prof (render thread): each eviction is a buffer a later frame may re-create.
   public static long ttlEvictions;
   public static long ttlEvictedBytes;
   public static long capacityEvictions;
   public static long capacityEvictedBytes;
   public static long oversizeRejects;
   public static long warmHits;
   public static long warmMisses;

   // Peak-demand accounting (all pools): session high-water marks, persisted until the next /aeterna prof start
   public static long retainedBytes;
   public static long retainedBuffers;
   public static long peakRetainedBytes;
   public static long peakRetainedBuffers;
   // index = size class (request / 256 KiB, last slot = everything larger)
   public static final long[] CLASS_MISSES = new long[CLASS_SLOTS];
   public static final int[] CLASS_PEAK_WARM = new int[CLASS_SLOTS];

   private GpuBuffer[] buffers = new GpuBuffer[MAX_BUFFERS];
   private long[] lastUsedNs = new long[MAX_BUFFERS];
   private final int[] warmByClass = new int[CLASS_SLOTS];
   private int count;
   private long totalBytes;

   public static boolean peakMode() {
      return HudWaveStats.warmPoolPeak;
   }

   public static int sizeClass(long bytes) {
      long c = (bytes + SIZE_CLASS_BYTES - 1L) / SIZE_CLASS_BYTES;
      return (int)Math.max(0L, Math.min(CLASS_SLOTS - 1, c));
   }

   public int count() {
      return this.count;
   }

   public long totalBytes() {
      return this.totalBytes;
   }

   public @Nullable GpuBuffer acquireBestFit(int minSize, int maxSize) {
      int bestIdx = -1;
      long bestSize = (long)maxSize + 1L;
      for (int i = 0; i < this.count; i++) {
         GpuBuffer candidate = this.buffers[i];
         if (candidate.isClosed()) {
            this.removeAt(i);
            i--;
            continue;
         }
         long size = candidate.size();
         if (size >= (long)minSize && size < bestSize) {
            bestIdx = i;
            bestSize = size;
         }
      }
      if (bestIdx < 0) {
         warmMisses++;
         CLASS_MISSES[sizeClass(minSize)]++;
         return null;
      }
      warmHits++;
      return this.removeAt(bestIdx);
   }

   public void absorbAvailable(List<GpuBuffer> available, long nowNs) {
      if (available.isEmpty()) {
         return;
      }
      for (int i = 0, n = available.size(); i < n; i++) {
         GpuBuffer buf = available.get(i);
         if (buf != null && !buf.isClosed()) {
            this.offer(buf, nowNs);
         }
      }
      available.clear();
   }

   public void offer(GpuBuffer buffer, long nowNs) {
      long size = buffer.size();
      boolean peak = peakMode();
      if (size <= 0L || !peak && size > MAX_BYTES) {
         oversizeRejects++;
         buffer.close();
         return;
      }
      if (!peak) {
         // Keep most recently used slots at higher indices so index 0 is oldest.
         while (this.count > 0 && (this.count >= MAX_BUFFERS || this.totalBytes + size > MAX_BYTES)) {
            GpuBuffer evicted = this.removeAt(0);
            capacityEvictions++;
            capacityEvictedBytes += evicted.size();
            evicted.close();
         }
      }
      if (this.count == this.buffers.length) {
         this.buffers = Arrays.copyOf(this.buffers, this.count * 2);
         this.lastUsedNs = Arrays.copyOf(this.lastUsedNs, this.count * 2);
      }
      this.buffers[this.count] = buffer;
      this.lastUsedNs[this.count] = nowNs;
      this.count++;
      this.totalBytes += size;
      int c = sizeClass(size);
      if (++this.warmByClass[c] > CLASS_PEAK_WARM[c]) {
         CLASS_PEAK_WARM[c] = this.warmByClass[c];
      }
      retainedBytes += size;
      retainedBuffers++;
      if (retainedBytes > peakRetainedBytes) {
         peakRetainedBytes = retainedBytes;
      }
      if (retainedBuffers > peakRetainedBuffers) {
         peakRetainedBuffers = retainedBuffers;
      }
   }

   public void evictExpired(long nowNs) {
      boolean peak = peakMode();
      int write = 0;
      long newBytes = 0L;
      for (int i = 0; i < this.count; i++) {
         GpuBuffer buf = this.buffers[i];
         long stamp = this.lastUsedNs[i];
         if (buf.isClosed()) {
            this.buffers[i] = null;
            this.untrack(buf.size());
            continue;
         }
         if (!peak && nowNs - stamp >= IDLE_TTL_NS) {
            this.buffers[i] = null;
            ttlEvictions++;
            ttlEvictedBytes += buf.size();
            this.untrack(buf.size());
            buf.close();
            continue;
         }
         this.buffers[write] = buf;
         this.lastUsedNs[write] = stamp;
         newBytes += buf.size();
         write++;
      }
      for (int i = write; i < this.count; i++) {
         this.buffers[i] = null;
      }
      this.count = write;
      this.totalBytes = newBytes;
   }

   public void closeAll() {
      for (int i = 0; i < this.count; i++) {
         GpuBuffer buf = this.buffers[i];
         this.buffers[i] = null;
         if (buf != null) {
            this.untrack(buf.size());
            if (!buf.isClosed()) {
               buf.close();
            }
         }
      }
      this.count = 0;
      this.totalBytes = 0L;
   }

   private void untrack(long size) {
      int c = sizeClass(size);
      if (this.warmByClass[c] > 0) {
         this.warmByClass[c]--;
      }
      retainedBytes -= size;
      retainedBuffers--;
   }

   private GpuBuffer removeAt(int idx) {
      GpuBuffer removed = this.buffers[idx];
      long size = removed.size();
      this.totalBytes -= size;
      this.untrack(size);
      int tail = this.count - 1;
      for (int i = idx; i < tail; i++) {
         this.buffers[i] = this.buffers[i + 1];
         this.lastUsedNs[i] = this.lastUsedNs[i + 1];
      }
      this.buffers[tail] = null;
      this.count = tail;
      return removed;
   }

   public static void resetSessionPeaks() {
      peakRetainedBytes = retainedBytes;
      peakRetainedBuffers = retainedBuffers;
      Arrays.fill(CLASS_MISSES, 0L);
      Arrays.fill(CLASS_PEAK_WARM, 0);
   }

   public static String peakJson() {
      StringBuilder sb = new StringBuilder(256)
         .append("{\"mode\": \"").append(peakMode() ? "peakDemand" : "legacyTtl").append('"')
         .append(", \"sizeClassBytes\": ").append(SIZE_CLASS_BYTES)
         .append(", \"legacy\": {\"maxBuffers\": ").append(MAX_BUFFERS).append(", \"maxBytes\": ").append(MAX_BYTES)
         .append(", \"idleTtlMs\": ").append(IDLE_TTL_NS / 1_000_000L).append('}')
         .append(", \"retainedBytes\": ").append(retainedBytes)
         .append(", \"retainedBuffers\": ").append(retainedBuffers)
         .append(", \"peakRetainedBytes\": ").append(peakRetainedBytes)
         .append(", \"peakRetainedBuffers\": ").append(peakRetainedBuffers)
         .append(", \"byClass\": {");
      boolean first = true;
      for (int c = 0; c < CLASS_SLOTS; c++) {
         if (CLASS_MISSES[c] == 0L && CLASS_PEAK_WARM[c] == 0) {
            continue;
         }
         if (!first) {
            sb.append(", ");
         }
         first = false;
         sb.append('"').append((c * SIZE_CLASS_BYTES) >> 10).append("K\": {\"misses\": ").append(CLASS_MISSES[c])
            .append(", \"peakWarm\": ").append(CLASS_PEAK_WARM[c]).append('}');
      }
      return sb.append("}}").toString();
   }
}
