package io.github.aeterna.gpu;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuFence;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.Aeterna;
import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.List;
import java.util.function.LongSupplier;
import org.jspecify.annotations.Nullable;
import org.lwjgl.system.MemoryUtil;

// GpuBuffer allocator; retired buffers return to size-bucketed free lists only after their GPU fence completes ->
// no in-flight Vulkan frame sees one freed/overwritten, and world swaps / rebuilds reuse warm VRAM buffers without vmaCreateBuffer churn.
public final class GpuRetainedPool {
   private static final int BUFFER_ALIGNMENT = 4096;
   private static final int MIN_BUCKET_SHIFT = 12; // 4 KiB
   private static final int MAX_BUCKET_SHIFT = 22; // 4 MiB
   private static final int BUCKET_COUNT = (MAX_BUCKET_SHIFT - MIN_BUCKET_SHIFT) + 1;
   private static final int MAX_POOLED_PER_BUCKET = 32;
   private static final long MAX_POOLED_BYTES = 64L * 1024L * 1024L;

   private static final List<PendingRetire> PENDING_RETIRE = new ArrayList<>();
   @SuppressWarnings("unchecked")
   private static final List<GpuBuffer>[] FREE_BUCKETS = new List[BUCKET_COUNT];
   private static @Nullable ByteBuffer stagingDirect;
   private static long liveBytes;
   private static int liveBuffers;
   private static long pooledBytes;
   private static int pooledBuffers;
   private static int textureBindFrame = 1;

   public static long poolHits;
   public static long poolMisses;

   static {
      for (int i = 0; i < BUCKET_COUNT; i++) {
         FREE_BUCKETS[i] = new ArrayList<>();
      }
   }

   private GpuRetainedPool() {
   }

   public static void nextTextureFrame() {
      textureBindFrame++;
   }

   public static int textureBindFrame() {
      return textureBindFrame;
   }

   public static long liveBytes() {
      return liveBytes;
   }

   public static int liveBuffers() {
      return liveBuffers;
   }

   public static long pooledBytes() {
      return pooledBytes;
   }

   public static int pooledBuffers() {
      return pooledBuffers;
   }

   public static int pendingRetireCount() {
      return PENDING_RETIRE.size();
   }

   public static void resetStats() {
      poolHits = 0L;
      poolMisses = 0L;
   }

   public static GpuBuffer createVertexBuffer(String label, int sizeBytes) {
      int allocSize = poolAllocSize(sizeBytes);
      int bucketIdx = bucketIndexForExactSize(allocSize);
      if (bucketIdx >= 0) {
         GpuBuffer reused = popPooled(bucketIdx);
         if (reused == null && !PENDING_RETIRE.isEmpty()) {
            pollRetired();
            reused = popPooled(bucketIdx);
         }
         if (reused != null) {
            poolHits++;
            return reused;
         }
      }
      poolMisses++;
      GpuDevice device = RenderSystem.getDevice();
      GpuBuffer buffer = device.createBuffer(() -> label, GpuBuffer.USAGE_VERTEX | GpuBuffer.USAGE_COPY_DST, allocSize);
      liveBytes += buffer.size();
      liveBuffers++;
      return buffer;
   }

   private static @Nullable GpuBuffer popPooled(int bucketIdx) {
      List<GpuBuffer> bucket = FREE_BUCKETS[bucketIdx];
      while (!bucket.isEmpty()) {
         GpuBuffer buf = bucket.remove(bucket.size() - 1);
         pooledBytes = Math.max(0L, pooledBytes - buf.size());
         pooledBuffers = Math.max(0, pooledBuffers - 1);
         if (!buf.isClosed()) {
            return buf;
         }
         liveBytes = Math.max(0L, liveBytes - buf.size());
         liveBuffers = Math.max(0, liveBuffers - 1);
      }
      return null;
   }

   public static void uploadSegments(GpuBuffer dst, long dstOffset, List<byte[]> segments) {
      int total = 0;
      for (int i = 0, n = segments.size(); i < n; i++) {
         total += segments.get(i).length;
      }
      if (total <= 0) {
         return;
      }

      ByteBuffer buf = ensureStaging(total);
      buf.clear();
      for (int i = 0, n = segments.size(); i < n; i++) {
         buf.put(segments.get(i));
      }
      buf.flip();

      CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
      encoder.writeToBuffer(dst.slice(dstOffset, total), buf);
   }

   public static void uploadBytes(GpuBuffer dst, long dstOffset, byte[] data) {
      if (data.length <= 0) {
         return;
      }
      ByteBuffer buf = ensureStaging(data.length);
      buf.clear();
      buf.put(data);
      buf.flip();

      CommandEncoder encoder = RenderSystem.getDevice().createCommandEncoder();
      encoder.writeToBuffer(dst.slice(dstOffset, data.length), buf);
   }

   public static void retire(@Nullable GpuBuffer buffer) {
      if (buffer == null || buffer.isClosed()) {
         return;
      }
      GpuFence fence = null;
      try {
         fence = RenderSystem.getDevice().createCommandEncoder().createFence();
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to create GPU retirement fence; deferring buffer close by 3 frames", t);
      }
      PENDING_RETIRE.add(new PendingRetire(buffer, fence, fence == null ? 3 : 0));
      io.github.aeterna.Diagnostics.notePendingRetire(PENDING_RETIRE.size());
   }

   // Once/frame, non-blocking.
   public static void pollRetired() {
      if (PENDING_RETIRE.isEmpty()) {
         return;
      }
      Iterator<PendingRetire> it = PENDING_RETIRE.iterator();
      while (it.hasNext()) {
         PendingRetire pending = it.next();
         boolean completed;
         if (pending.fence == null) {
            completed = --pending.fallbackFrames <= 0;
         } else {
            try {
               completed = pending.fence.awaitCompletion(0L);
            } catch (Throwable t) {
               Aeterna.LOG.warn("Failed to poll GPU retirement fence; deferring buffer close", t);
               completed = false;
            }
         }
         if (completed) {
            recycleOrCloseEntry(pending);
            it.remove();
         }
      }
   }

   // Shutdown / disable / device close: force-complete everything and destroy all pooled + staging buffers.
   public static void closeAll() {
      // owners first: what they retire lands in PENDING_RETIRE / FencedRing and is closed below, not left queued
      RetainedModelEngine.releaseGpu();
      RetainedItemEngine.LEVEL_INSTANCES.close();
      RetainedItemEngine.HAND_INSTANCES.close();
      RetainedTextEngine.INSTANCES.close();
      SodiumRendererPool.closeAll();
      GpuVertexSlabPool.closeAll();
      for (int i = 0, n = PENDING_RETIRE.size(); i < n; i++) {
         PendingRetire pending = PENDING_RETIRE.get(i);
         try {
            if (pending.fence != null) {
               pending.fence.awaitCompletion(GpuFence.NO_TIMEOUT);
            }
         } catch (Throwable ignored) {
         }
         closeEntry(pending);
      }
      PENDING_RETIRE.clear();

      for (int b = 0; b < BUCKET_COUNT; b++) {
         List<GpuBuffer> bucket = FREE_BUCKETS[b];
         for (int i = 0, n = bucket.size(); i < n; i++) {
            closePooledBuffer(bucket.get(i));
         }
         bucket.clear();
      }
      pooledBytes = 0L;
      pooledBuffers = 0;

      if (stagingDirect != null) {
         MemoryUtil.memFree(stagingDirect);
         stagingDirect = null;
      }
      SodiumStagingPool.closeAll();
      FencedRing.closeRetired();
   }

   static int alignUp(int bytes) {
      return Math.max(BUFFER_ALIGNMENT, ((bytes + BUFFER_ALIGNMENT - 1) / BUFFER_ALIGNMENT) * BUFFER_ALIGNMENT);
   }

   static int poolAllocSize(int sizeBytes) {
      int clamped = Math.max(BUFFER_ALIGNMENT, sizeBytes);
      int maxBucketSize = 1 << MAX_BUCKET_SHIFT;
      if (clamped > maxBucketSize) {
         return alignUp(clamped);
      }
      int highest = Integer.highestOneBit(clamped - 1);
      int pow2 = highest << 1;
      return Math.max(BUFFER_ALIGNMENT, pow2);
   }

   static int bucketIndexForExactSize(long sizeBytes) {
      if (sizeBytes < BUFFER_ALIGNMENT || sizeBytes > (1L << MAX_BUCKET_SHIFT) || (sizeBytes & (sizeBytes - 1L)) != 0L) {
         return -1;
      }
      return Long.numberOfTrailingZeros(sizeBytes) - MIN_BUCKET_SHIFT;
   }

   // Pure; unit-testable w/o Vulkan device.
   static int drainCompleted(List<PendingRetireEntry> queue, LongSupplier waitZeroNs, java.util.function.Consumer<Object> closer) {
      int closed = 0;
      Iterator<PendingRetireEntry> it = queue.iterator();
      while (it.hasNext()) {
         PendingRetireEntry entry = it.next();
         if (entry.poll.getAsLong() != 0L) {
            closer.accept(entry.resource);
            it.remove();
            closed++;
         }
      }
      return closed;
   }

   private static ByteBuffer ensureStaging(int minBytes) {
      ByteBuffer current = stagingDirect;
      if (current == null || current.capacity() < minBytes) {
         int newCap = Math.max(65536, alignUp(minBytes));
         if (current != null) {
            MemoryUtil.memFree(current);
         }
         current = MemoryUtil.memAlloc(newCap);
         stagingDirect = current;
      }
      return current;
   }

   private static void recycleOrCloseEntry(PendingRetire pending) {
      try {
         if (pending.fence != null) {
            pending.fence.close();
         }
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to close GPU retirement fence", t);
      }
      GpuBuffer buffer = pending.buffer;
      if (buffer.isClosed()) {
         return;
      }
      long size = buffer.size();
      int bucketIdx = bucketIndexForExactSize(size);
      if (Aeterna.enabled
         && bucketIdx >= 0
         && FREE_BUCKETS[bucketIdx].size() < MAX_POOLED_PER_BUCKET
         && pooledBytes + size <= MAX_POOLED_BYTES) {
         FREE_BUCKETS[bucketIdx].add(buffer);
         pooledBytes += size;
         pooledBuffers++;
         return;
      }
      closePooledBuffer(buffer);
   }

   private static void closeEntry(PendingRetire pending) {
      try {
         if (pending.fence != null) {
            pending.fence.close();
         }
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to close GPU retirement fence", t);
      }
      closePooledBuffer(pending.buffer);
   }

   private static void closePooledBuffer(GpuBuffer buffer) {
      try {
         if (!buffer.isClosed()) {
            liveBytes = Math.max(0L, liveBytes - buffer.size());
            liveBuffers = Math.max(0, liveBuffers - 1);
            buffer.close();
         }
      } catch (Throwable t) {
         Aeterna.LOG.warn("Failed to close retired GPU buffer", t);
      }
   }

   static final class PendingRetire {
      final GpuBuffer buffer;
      final @Nullable GpuFence fence;
      int fallbackFrames;

      PendingRetire(GpuBuffer buffer, @Nullable GpuFence fence, int fallbackFrames) {
         this.buffer = buffer;
         this.fence = fence;
         this.fallbackFrames = fallbackFrames;
      }
   }

   static final class PendingRetireEntry {
      final Object resource;
      final LongSupplier poll;

      PendingRetireEntry(Object resource, LongSupplier poll) {
         this.resource = resource;
         this.poll = poll;
      }
   }
}
