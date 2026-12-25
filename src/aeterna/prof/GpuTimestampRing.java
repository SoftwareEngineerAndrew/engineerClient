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
 * 4-slot rotating RenderPearl GpuQueryPool ring for non-blocking per-pass GPU timestamp profiling on Vulkan 1.2+, one slot per
 * FRAME: AeternaProfiler.onFrameStart rotates on the render thread and harvests the slot written SLOTS frames ago (the GPU runs at
 * most 2 submits behind). Until 2026-12-10 it rotated on every encoder submit: an extra submit per frame split a frame across slots
 * (halving gpuAvg) and under Polydium the harvest ran on its PresentThread, racing the render thread's pass recording.
 * A frame with a missing or wrapped timestamp is not averaged (partialFrames); passes past the per-frame slots are counted
 * (pairsDropped, truncatedFrames), never silently lost. Works identically with or without Polydium/Sodium.
 */
public final class GpuTimestampRing {
   public static final int SLOTS = 4;

   private @Nullable GpuQueryPool queryPool;
   private double nanosPerTick = 1.0;
   private boolean available;
   // pass pairs per frame (Tunables.profGpuMaxPairs at init: the pool is sized from it)
   private int maxPairs = 1;
   private int queriesPerSlot = 2;

   private int curSlot;
   private final long[] slotFrameIndex = new long[SLOTS];
   private final int[] slotPairCount = new int[SLOTS];
   private int[][] slotPairBucket = new int[SLOTS][1];
   private final boolean[] slotHasData = new boolean[SLOTS];
   private final boolean[] slotTruncated = new boolean[SLOTS];

   // Current open pair inside curSlot (-1 if none)
   private int openPairIndex = -1;
   private long droppedFrames;
   private long harvestedFrames;
   private long partialFrames;
   private long pairsDropped;
   private long truncatedFrames;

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
         this.maxPairs = Math.max(1, io.github.aeterna.Tunables.profGpuMaxPairs);
         this.queriesPerSlot = maxPairs * 2;
         this.slotPairBucket = new int[SLOTS][maxPairs];
         this.queryPool = device.createTimestampQueryPool(SLOTS * queriesPerSlot);
         this.nanosPerTick = period;
         this.available = true;
         this.curSlot = 0;
         this.openPairIndex = -1;
         this.droppedFrames = 0L;
         this.harvestedFrames = 0L;
         this.partialFrames = 0L;
         this.pairsDropped = 0L;
         this.truncatedFrames = 0L;
         for (int i = 0; i < SLOTS; i++) {
            slotHasData[i] = false;
            slotTruncated[i] = false;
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

   public long partialFrames() {
      return partialFrames;
   }

   public long pairsDropped() {
      return pairsDropped;
   }

   public long truncatedFrames() {
      return truncatedFrames;
   }

   public int maxPairs() {
      return maxPairs;
   }

   public void beginFrame(long frameIndex) {
      if (!isAvailable()) {
         return;
      }
      slotFrameIndex[curSlot] = frameIndex;
      slotPairCount[curSlot] = 0;
      slotHasData[curSlot] = false;
      slotTruncated[curSlot] = false;
      openPairIndex = -1;
   }

   // a pass past this frame's slots: counted, not timed
   private boolean full() {
      if (slotPairCount[curSlot] < maxPairs) {
         return false;
      }
      pairsDropped++;
      if (!slotTruncated[curSlot]) {
         slotTruncated[curSlot] = true;
         truncatedFrames++;
      }
      return true;
   }

   public void beginPass(RenderPass pass, int bucket) {
      if (!isAvailable() || openPairIndex >= 0) {
         return;
      }
      if (full()) {
         return;
      }
      int pair = slotPairCount[curSlot];
      try {
         int queryIdx = curSlot * queriesPerSlot + pair * 2;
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
         int queryIdx = curSlot * queriesPerSlot + openPairIndex * 2 + 1;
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
      if (full()) {
         return;
      }
      int pair = slotPairCount[curSlot];
      try {
         int queryIdx = curSlot * queriesPerSlot + pair * 2;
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
         int queryIdx = curSlot * queriesPerSlot + openPairIndex * 2 + 1;
         encoder.writeTimestamp(queryPool, queryIdx);
         slotPairCount[curSlot] = openPairIndex + 1;
         slotHasData[curSlot] = true;
      } catch (Throwable ignored) {
      } finally {
         openPairIndex = -1;
      }
   }

   /**
    * Frame boundary (render thread, before beginFrame): advances the ring and non-blockingly harvests the slot about to be reused,
    * written SLOTS frames ago. Returns that frame's total GPU pass nanos, or -1L if unavailable, empty or partial (not averaged).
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
      int base = curSlot * queriesPerSlot;
      int count = pairs * 2;
      slotHasData[curSlot] = false;
      slotPairCount[curSlot] = 0;

      try {
         OptionalLong[] vals = queryPool.getValues(base, count);
         if (!complete(vals, pairs)) {
            // a partial sum is not this frame's GPU time: counted, not averaged
            partialFrames++;
            return -1L;
         }
         return accumulateTicks(vals, slotPairBucket[curSlot], pairs, nanosPerTick, outBucketNs);
      } catch (Throwable t) {
         droppedFrames++;
         return -1L;
      }
   }

   /** Every pair's start and end are available and in order. */
   public static boolean complete(OptionalLong[] vals, int pairs) {
      for (int i = 0; i < pairs; i++) {
         OptionalLong a = vals[i * 2];
         OptionalLong b = vals[i * 2 + 1];
         if (a == null || b == null || a.isEmpty() || b.isEmpty() || b.getAsLong() < a.getAsLong()) {
            return false;
         }
      }
      return true;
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
