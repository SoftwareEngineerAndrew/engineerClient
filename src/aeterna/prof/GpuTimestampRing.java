package io.github.aeterna.prof;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.GpuQueryPool;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.GpuDevice;
import io.github.aeterna.Aeterna;
import java.util.OptionalLong;
import org.jspecify.annotations.Nullable;

/**
 * 4-slot rotating RenderPearl GpuQueryPool ring (> MAX_SUBMITS_IN_FLIGHT = 2)
 * for non-blocking per-pass GPU timestamp profiling on Vulkan 1.2+.
 * Works identically with or without Polydium/Sodium.
 */
public final class GpuTimestampRing {
   public static final int SLOTS = 4;
   public static final int MAX_PAIRS_PER_FRAME = 32;
   public static final int QUERIES_PER_SLOT = MAX_PAIRS_PER_FRAME * 2;
   public static final int TOTAL_QUERIES = SLOTS * QUERIES_PER_SLOT;

   private @Nullable GpuQueryPool queryPool;
   private double nanosPerTick = 1.0;
   private boolean available;

   private int curSlot;
   private final long[] slotFrameIndex = new long[SLOTS];
   private final int[] slotPairCount = new int[SLOTS];
   private final int[][] slotPairBucket = new int[SLOTS][MAX_PAIRS_PER_FRAME];
   private final boolean[] slotHasData = new boolean[SLOTS];

   // Current open pair inside curSlot (-1 if none)
   private int openPairIndex = -1;
   private long droppedFrames;
   private long harvestedFrames;

   public boolean init() {
      close();
      try {
         GpuDevice device = RenderSystem.getDevice();
         if (device == null) {
            return false;
         }
         float period = device.getDeviceInfo().timestampPeriod();
         if (!(period > 0.0f) || Float.isNaN(period) || Float.isInfinite(period)) {
            return false;
         }
         this.queryPool = device.createTimestampQueryPool(TOTAL_QUERIES);
         this.nanosPerTick = period;
         this.available = true;
         this.curSlot = 0;
         this.openPairIndex = -1;
         this.droppedFrames = 0L;
         this.harvestedFrames = 0L;
         for (int i = 0; i < SLOTS; i++) {
            slotHasData[i] = false;
            slotPairCount[i] = 0;
            slotFrameIndex[i] = -1L;
         }
         return true;
      } catch (Throwable t) {
         Aeterna.LOG.warn("[Aeterna][Prof] GPU timestamp pool unavailable: {}", t.toString());
         this.available = false;
         return false;
      }
   }

   public boolean isAvailable() {
      return available && queryPool != null;
   }

   public long droppedFrames() {
      return droppedFrames;
   }

   public long harvestedFrames() {
      return harvestedFrames;
   }

   public void beginFrame(long frameIndex) {
      if (!isAvailable()) {
         return;
      }
      slotFrameIndex[curSlot] = frameIndex;
      slotPairCount[curSlot] = 0;
      slotHasData[curSlot] = false;
      openPairIndex = -1;
   }

   public void beginPass(RenderPass pass, int bucket) {
      if (!isAvailable() || openPairIndex >= 0) {
         return;
      }
      int pair = slotPairCount[curSlot];
      if (pair >= MAX_PAIRS_PER_FRAME) {
         return;
      }
      try {
         int queryIdx = curSlot * QUERIES_PER_SLOT + pair * 2;
         pass.writeTimestamp(queryPool, queryIdx);
         slotPairBucket[curSlot][pair] = bucket;
         openPairIndex = pair;
      } catch (Throwable ignored) {
         openPairIndex = -1;
      }
   }

   public void endPass(RenderPass pass) {
      if (!isAvailable() || openPairIndex < 0) {
         return;
      }
      try {
         int queryIdx = curSlot * QUERIES_PER_SLOT + openPairIndex * 2 + 1;
         pass.writeTimestamp(queryPool, queryIdx);
         slotPairCount[curSlot] = openPairIndex + 1;
         slotHasData[curSlot] = true;
      } catch (Throwable ignored) {
      } finally {
         openPairIndex = -1;
      }
   }

   public void writeEncoderPairStart(CommandEncoder encoder, int bucket) {
      if (!isAvailable() || openPairIndex >= 0) {
         return;
      }
      int pair = slotPairCount[curSlot];
      if (pair >= MAX_PAIRS_PER_FRAME) {
         return;
      }
      try {
         int queryIdx = curSlot * QUERIES_PER_SLOT + pair * 2;
         encoder.writeTimestamp(queryPool, queryIdx);
         slotPairBucket[curSlot][pair] = bucket;
         openPairIndex = pair;
      } catch (Throwable ignored) {
         openPairIndex = -1;
      }
   }

   public void writeEncoderPairEnd(CommandEncoder encoder) {
      if (!isAvailable() || openPairIndex < 0) {
         return;
      }
      try {
         int queryIdx = curSlot * QUERIES_PER_SLOT + openPairIndex * 2 + 1;
         encoder.writeTimestamp(queryPool, queryIdx);
         slotPairCount[curSlot] = openPairIndex + 1;
         slotHasData[curSlot] = true;
      } catch (Throwable ignored) {
      } finally {
         openPairIndex = -1;
      }
   }

   /**
    * Advances the ring and non-blockingly harvests the oldest slot (3 frames old).
    * Returns total GPU span nanos for that harvested frame, or -1L if unavailable/empty.
    */
   public long rotateAndHarvest(long[] outBucketNs) {
      if (!isAvailable()) {
         return -1L;
      }
      curSlot = (curSlot + 1) % SLOTS;
      if (!slotHasData[curSlot] || slotPairCount[curSlot] <= 0) {
         return -1L;
      }
      int pairs = slotPairCount[curSlot];
      int base = curSlot * QUERIES_PER_SLOT;
      int count = pairs * 2;
      slotHasData[curSlot] = false;
      slotPairCount[curSlot] = 0;

      try {
         OptionalLong[] vals = queryPool.getValues(base, count);
         return accumulateTicks(vals, slotPairBucket[curSlot], pairs, nanosPerTick, outBucketNs);
      } catch (Throwable t) {
         droppedFrames++;
         return -1L;
      }
   }

   /**
    * Pure helper exposed for headless JUnit testing of tick wrap & partial availability.
    */
   public static long accumulateTicks(
      OptionalLong[] vals, int[] pairBuckets, int pairs, double nanosPerTick, long[] outBucketNs
   ) {
      long totalNs = 0L;
      boolean any = false;
      for (int i = 0; i < pairs; i++) {
         OptionalLong startOpt = vals[i * 2];
         OptionalLong endOpt = vals[i * 2 + 1];
         if (startOpt == null || endOpt == null || startOpt.isEmpty() || endOpt.isEmpty()) {
            continue;
         }
         long deltaTicks = endOpt.getAsLong() - startOpt.getAsLong();
         if (deltaTicks < 0L) {
            continue;
         }
         long ns = Math.round(deltaTicks * nanosPerTick);
         int b = pairBuckets[i];
         if (b >= 0 && b < outBucketNs.length) {
            outBucketNs[b] += ns;
         }
         totalNs += ns;
         any = true;
      }
      return any ? totalNs : -1L;
   }

   public void noteHarvestResult(long totalNs) {
      if (totalNs >= 0L) {
         harvestedFrames++;
      } else {
         droppedFrames++;
      }
   }

   public void close() {
      available = false;
      openPairIndex = -1;
      GpuQueryPool pool = this.queryPool;
      this.queryPool = null;
      if (pool != null) {
         try {
            pool.close();
         } catch (Throwable ignored) {
         }
      }
   }
}
