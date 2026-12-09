package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBuffer;
import java.util.List;
import org.jspecify.annotations.Nullable;

/**
 * Per-pool warm buffer cache for vanilla's {@code StagedVertexBuffer$GpuBufferPool}.
 *
 * <p>Polydium evicts idle buffers after 60 render frames (~15-30 ms at 2000-3800 FPS), causing
 * continuous 256 KiB VMA buffer recreation churn across 20 Hz HUD updates and frame bursts.
 * Draining recycled buffers here before Polydium ages them replaces frame-count eviction with
 * a wall-clock idle TTL (10s) bounded by a per-pool count and byte cap.
 */
public final class StagedBufferWarmPool {
   public static final int MAX_BUFFERS = 16;
   public static final long MAX_BYTES = 16L * 1024L * 1024L;
   public static final long IDLE_TTL_NS = 10_000_000_000L;

   // Global eviction counters for /aeterna prof (render thread): each eviction is a buffer a later frame may re-create.
   public static long ttlEvictions;
   public static long ttlEvictedBytes;
   public static long capacityEvictions;
   public static long capacityEvictedBytes;
   public static long oversizeRejects;
   public static long warmHits;
   public static long warmMisses;

   private final GpuBuffer[] buffers = new GpuBuffer[MAX_BUFFERS];
   private final long[] lastUsedNs = new long[MAX_BUFFERS];
   private int count;
   private long totalBytes;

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
      if (size <= 0L || size > MAX_BYTES) {
         oversizeRejects++;
         buffer.close();
         return;
      }
      // Keep most recently used slots at higher indices so index 0 is oldest.
      while (this.count > 0 && (this.count >= MAX_BUFFERS || this.totalBytes + size > MAX_BYTES)) {
         GpuBuffer evicted = this.removeAt(0);
         capacityEvictions++;
         capacityEvictedBytes += evicted.size();
         evicted.close();
      }
      this.buffers[this.count] = buffer;
      this.lastUsedNs[this.count] = nowNs;
      this.count++;
      this.totalBytes += size;
   }

   public void evictExpired(long nowNs) {
      int write = 0;
      long newBytes = 0L;
      for (int i = 0; i < this.count; i++) {
         GpuBuffer buf = this.buffers[i];
         long stamp = this.lastUsedNs[i];
         if (buf.isClosed()) {
            this.buffers[i] = null;
            continue;
         }
         if (nowNs - stamp >= IDLE_TTL_NS) {
            this.buffers[i] = null;
            ttlEvictions++;
            ttlEvictedBytes += buf.size();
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
         if (buf != null && !buf.isClosed()) {
            buf.close();
         }
      }
      this.count = 0;
      this.totalBytes = 0L;
   }

   private GpuBuffer removeAt(int idx) {
      GpuBuffer removed = this.buffers[idx];
      this.totalBytes -= removed.size();
      int tail = this.count - 1;
      for (int i = idx; i < tail; i++) {
         this.buffers[i] = this.buffers[i + 1];
         this.lastUsedNs[i] = this.lastUsedNs[i + 1];
      }
      this.buffers[tail] = null;
      this.count = tail;
      return removed;
   }
}
