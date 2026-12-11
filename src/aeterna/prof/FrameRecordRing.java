package io.github.aeterna.prof;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Streaming, zero-allocation frame-time histogram and summary accumulator for /aeterna prof.
 * Captures 100% of Render-thread frames with 0.01 ms resolution (0..40.96 ms) plus exact
 * overflow tracking (> 40.96 ms), per-context stats, and a bounded top-N worst-frame list.
 */
public final class FrameRecordRing {
   // 0.01 ms buckets covering [0.00 ms, 40.96 ms)
   public static final int HIST_BUCKETS = 4096;
   public static final int MAX_WORST_FRAMES = 25;

   /** Frame-time distribution: 0.01 ms histogram + overflow, totals and threshold counts. Zero-allocation per frame. */
   public static final class Dist {
      private final int[] hist = new int[HIST_BUCKETS];
      private final List<Long> overflowNs = new ArrayList<>(64);
      private long frames;
      private long totalNs;
      private long maxNs;
      private long ge2ms;
      private long ge5ms;
      private long ge10ms;
      private long ge16ms;

      void reset() {
         Arrays.fill(hist, 0);
         overflowNs.clear();
         frames = 0L;
         totalNs = 0L;
         maxNs = 0L;
         ge2ms = 0L;
         ge5ms = 0L;
         ge10ms = 0L;
         ge16ms = 0L;
      }

      void add(long ns) {
         frames++;
         totalNs += ns;
         if (ns > maxNs) {
            maxNs = ns;
         }
         if (ns >= 2_000_000L) {
            ge2ms++;
            if (ns >= 5_000_000L) {
               ge5ms++;
               if (ns >= 10_000_000L) {
                  ge10ms++;
                  if (ns >= 16_000_000L) {
                     ge16ms++;
                  }
               }
            }
         }
         int bucket = (int)(ns / 10_000L); // 0.01 ms
         if (bucket < HIST_BUCKETS) {
            hist[bucket]++;
         } else {
            overflowNs.add(ns);
         }
      }

      public long frames() {
         return frames;
      }

      public double avgMs() {
         return frames == 0L ? 0.0 : (totalNs / (double)frames) / 1_000_000.0;
      }

      public double maxMs() {
         return maxNs / 1_000_000.0;
      }

      public long ge2msCount() {
         return ge2ms;
      }

      public long ge5msCount() {
         return ge5ms;
      }

      public long ge10msCount() {
         return ge10ms;
      }

      public long ge16msCount() {
         return ge16ms;
      }

      /** Percentile p in [0.0, 100.0] in milliseconds. */
      public double percentileMs(double p) {
         if (frames == 0L) {
            return 0.0;
         }
         long target = Math.min(frames, Math.max(1L, (long)Math.ceil(frames * (p / 100.0))));
         long seen = 0L;
         for (int i = 0; i < HIST_BUCKETS; i++) {
            seen += hist[i];
            if (seen >= target) {
               return i * 0.01;
            }
         }
         if (overflowNs.isEmpty()) {
            return maxMs();
         }
         long[] sorted = new long[overflowNs.size()];
         for (int i = 0; i < sorted.length; i++) {
            sorted[i] = overflowNs.get(i);
         }
         Arrays.sort(sorted);
         int idx = (int)Math.min(sorted.length - 1, Math.max(0L, target - seen - 1L));
         return sorted[idx] / 1_000_000.0;
      }
   }

   // every frame (the session's real cost) and focused frames only: an unfocused window is capped by vanilla (60 fps on the
   // pause screen), so its 16.7 ms frames are not spikes and must not move the headline percentiles (1210-221432: 914 of them)
   private final Dist all = new Dist();
   private final Dist focused = new Dist();

   // Cumulative CPU phase nanos
   public long sumTickNs;
   public long sumPollEventsNs;
   public long sumExtractWorldNs;
   public long sumExtractGuiNs;
   public long sumWorldSubmitNs;
   public long sumHudCaptureNs;
   public long sumGuiRenderNs;
   public long sumPresentWaitNs;
   public long sumPresentSubmitNs;
   public long sumPresentBlitNs;

   // Cumulative per-bucket GPU & CPU submit metrics
   public final long[] sumGpuPassNs = new long[ProfPassBucket.COUNT];
   public final long[] sumCpuPassNs = new long[ProfPassBucket.COUNT];
   public final long[] sumDraws = new long[ProfPassBucket.COUNT];
   public final long[] sumInstancedDraws = new long[ProfPassBucket.COUNT];
   public final long[] sumMultiDraws = new long[ProfPassBucket.COUNT];
   public final long[] sumIndirectDraws = new long[ProfPassBucket.COUNT];
   public final long[] sumVertices = new long[ProfPassBucket.COUNT];
   public final long[] sumIndices = new long[ProfPassBucket.COUNT];
   public final long[] sumPipelineBinds = new long[ProfPassBucket.COUNT];
   public final long[] sumUniformWrites = new long[ProfPassBucket.COUNT];
   public final long[] sumTextureBinds = new long[ProfPassBucket.COUNT];
   public final long[] sumScissorChanges = new long[ProfPassBucket.COUNT];
   public final long[] sumRenderPassOpens = new long[ProfPassBucket.COUNT];
   public long gpuMeasuredFrames;
   public long sumGpuTotalNs;

   // Cumulative GPU memory & sync
   public long sumVmaCreates;
   public long sumVmaCreateNs;
   public long sumVmaBytes;
   public long sumStagingUploads;
   public long sumStagingBytes;
   public long sumVkWaitSemaphoresNs;
   public long sumVkAcquireNs;
   public long sumVkSubmitNs;
   public long sumVkPresentNs;

   // Per-context ("screen|area") aggregates
   public final Map<String, ContextStats> byContext = new LinkedHashMap<>();

   // Top-N slowest frames
   public final List<WorstFrame> worstFrames = new ArrayList<>(MAX_WORST_FRAMES + 1);
   private long worstMinNs;

   public void reset() {
      all.reset();
      focused.reset();

      sumTickNs = 0L;
      sumPollEventsNs = 0L;
      sumExtractWorldNs = 0L;
      sumExtractGuiNs = 0L;
      sumWorldSubmitNs = 0L;
      sumHudCaptureNs = 0L;
      sumGuiRenderNs = 0L;
      sumPresentWaitNs = 0L;
      sumPresentSubmitNs = 0L;
      sumPresentBlitNs = 0L;

      Arrays.fill(sumGpuPassNs, 0L);
      Arrays.fill(sumCpuPassNs, 0L);
      Arrays.fill(sumDraws, 0L);
      Arrays.fill(sumInstancedDraws, 0L);
      Arrays.fill(sumMultiDraws, 0L);
      Arrays.fill(sumIndirectDraws, 0L);
      Arrays.fill(sumVertices, 0L);
      Arrays.fill(sumIndices, 0L);
      Arrays.fill(sumPipelineBinds, 0L);
      Arrays.fill(sumUniformWrites, 0L);
      Arrays.fill(sumTextureBinds, 0L);
      Arrays.fill(sumScissorChanges, 0L);
      Arrays.fill(sumRenderPassOpens, 0L);
      gpuMeasuredFrames = 0L;
      sumGpuTotalNs = 0L;

      sumVmaCreates = 0L;
      sumVmaCreateNs = 0L;
      sumVmaBytes = 0L;
      sumStagingUploads = 0L;
      sumStagingBytes = 0L;
      sumVkWaitSemaphoresNs = 0L;
      sumVkAcquireNs = 0L;
      sumVkSubmitNs = 0L;
      sumVkPresentNs = 0L;

      byContext.clear();
      worstFrames.clear();
      worstMinNs = 0L;
   }

   public void recordFrame(
      long frameIndex,
      long frameDurationNs,
      ProfCounters c,
      long allocBytes,
      String contextKey,
      String fullContext
   ) {
      recordFrame(frameIndex, frameDurationNs, c, null, allocBytes, 0, 0, contextKey, fullContext, true);
   }

   public void recordFrame(
      long frameIndex,
      long frameDurationNs,
      ProfCounters c,
      @org.jspecify.annotations.Nullable ProfPhases phases,
      long allocBytes,
      int gcPauses,
      int gcCycles,
      String contextKey,
      String fullContext,
      boolean windowFocused
   ) {
      if (frameDurationNs < 0L) {
         frameDurationNs = 0L;
      }
      all.add(frameDurationNs);
      if (windowFocused) {
         focused.add(frameDurationNs);
      }

      sumTickNs += c.tickNs;
      sumPollEventsNs += c.pollEventsNs;
      sumExtractWorldNs += c.extractWorldNs;
      sumExtractGuiNs += c.extractGuiNs;
      sumWorldSubmitNs += c.worldSubmitNs;
      sumHudCaptureNs += c.hudCaptureNs;
      sumGuiRenderNs += c.guiRenderNs;
      sumPresentWaitNs += c.presentWaitNs;
      sumPresentSubmitNs += c.presentSubmitNs;
      sumPresentBlitNs += c.presentBlitNs;

      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         sumCpuPassNs[i] += c.cpuPassSubmitNs[i];
         sumDraws[i] += c.drawCalls[i];
         sumInstancedDraws[i] += c.instancedDraws[i];
         sumMultiDraws[i] += c.multiDraws[i];
         sumIndirectDraws[i] += c.indirectDraws[i];
         sumVertices[i] += c.vertices[i];
         sumIndices[i] += c.indices[i];
         sumPipelineBinds[i] += c.pipelineBinds[i];
         sumUniformWrites[i] += c.uniformWrites[i];
         sumTextureBinds[i] += c.textureBinds[i];
         sumScissorChanges[i] += c.scissorChanges[i];
         sumRenderPassOpens[i] += c.renderPassOpens[i];
      }

      sumVmaCreates += c.vmaBufferCreates;
      sumVmaCreateNs += c.vmaBufferCreateNs;
      sumVmaBytes += c.vmaBufferBytes;
      sumStagingUploads += c.stagingUploads;
      sumStagingBytes += c.stagingUploadBytes;
      sumVkWaitSemaphoresNs += c.vkWaitSemaphoresNs;
      sumVkAcquireNs += c.vkAcquireNextImageNs;
      sumVkSubmitNs += c.vkQueueSubmitNs;
      sumVkPresentNs += c.vkQueuePresentNs;

      ContextStats cs = byContext.get(contextKey);
      if (cs == null && byContext.size() < 64) {
         cs = new ContextStats();
         byContext.put(contextKey, cs);
      }
      if (cs != null) {
         cs.frames++;
         cs.totalNs += frameDurationNs;
         cs.allocBytes += allocBytes;
         cs.gcPauses += gcPauses;
         if (frameDurationNs > cs.maxNs) {
            cs.maxNs = frameDurationNs;
         }
         if (frameDurationNs >= 2_000_000L) {
            cs.ge2ms++;
         }
      }

      if (worstFrames.size() < MAX_WORST_FRAMES || frameDurationNs > worstMinNs) {
         insertWorst(new WorstFrame(
            frameIndex,
            frameDurationNs,
            c.tickNs,
            c.extractWorldNs,
            c.extractGuiNs,
            c.worldSubmitNs,
            c.hudCaptureNs,
            c.guiRenderNs,
            c.presentWaitNs,
            c.presentBlitNs,
            c.vkQueueSubmitNs,
            c.vkQueuePresentNs,
            c.pollEventsNs,
            c.vkAcquireNextImageNs,
            phases == null ? new long[ProfPhases.COUNT] : phases.frameNs.clone(),
            phases == null ? new long[ProfPhases.COUNT] : phases.frameAlloc.clone(),
            vmaDetail(c),
            c.slowPacketClass == null ? "" : c.slowPacketClass.getSimpleName() + " " + String.format(java.util.Locale.ROOT, "%.3fms", c.slowPacketNs / 1e6) + " of " + c.packetsHandled,
            c.slowTickClass == null ? "" : c.slowTickClass.getSimpleName() + " " + String.format(java.util.Locale.ROOT, "%.3fms of %.3fms", c.slowTickNs / 1e6, c.tickHandlersNs / 1e6),
            c.vmaBufferCreates,
            c.totalDraws(),
            c.hudRebuiltMask,
            allocBytes,
            gcPauses,
            gcCycles,
            fullContext,
            c.vkQueueSubmits,
            c.vkSemWaits
         ));
      }
   }

   private static String vmaDetail(ProfCounters c) {
      if (c.vmaLabelCount == 0) {
         return "";
      }
      StringBuilder sb = new StringBuilder(64);
      for (int i = 0; i < c.vmaLabelCount; i++) {
         if (i > 0) {
            sb.append(" | ");
         }
         sb.append(c.vmaLabels[i]).append(' ').append(c.vmaLabelBytes[i] >> 10).append("KB");
      }
      return sb.toString();
   }

   public void recordGpuHarvest(long totalGpuNs, long[] bucketGpuNs, String contextKey) {
      if (totalGpuNs < 0L) {
         return;
      }
      gpuMeasuredFrames++;
      sumGpuTotalNs += totalGpuNs;
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         sumGpuPassNs[i] += bucketGpuNs[i];
      }
      ContextStats cs = byContext.get(contextKey);
      if (cs != null) {
         cs.gpuFrames++;
         cs.gpuTotalNs += totalGpuNs;
      }
   }

   private void insertWorst(WorstFrame wf) {
      worstFrames.add(wf);
      worstFrames.sort(Comparator.comparingLong((WorstFrame w) -> w.durationNs).reversed());
      if (worstFrames.size() > MAX_WORST_FRAMES) {
         worstFrames.remove(worstFrames.size() - 1);
      }
      worstMinNs = worstFrames.get(worstFrames.size() - 1).durationNs;
   }

   public long totalFrames() {
      return all.frames();
   }

   public double avgMs() {
      return all.avgMs();
   }

   public double maxMs() {
      return all.maxMs();
   }

   public double percentileMs(double p) {
      return all.percentileMs(p);
   }

   /** Every frame, focused or not. */
   public Dist all() {
      return all;
   }

   /** Focused-window frames only: the headline frameTimesMs. */
   public Dist focused() {
      return focused;
   }

   public static final class ContextStats {
      public long frames;
      public long totalNs;
      public long maxNs;
      public long ge2ms;
      public long gpuFrames;
      public long gpuTotalNs;
      // render-thread bytes allocated and GC pauses (stop-the-world only) in this context
      public long allocBytes;
      public long gcPauses;
   }

   public record WorstFrame(
      long frameIndex,
      long durationNs,
      long tickNs,
      long extractWorldNs,
      long extractGuiNs,
      long worldSubmitNs,
      long hudCaptureNs,
      long guiRenderNs,
      long presentWaitNs,
      long presentBlitNs,
      long vkSubmitNs,
      long vkPresentNs,
      long pollEventsNs,
      long acquireNs,
      long[] phaseNs,
      long[] phaseAlloc,
      String vmaDetail,
      String slowPacket,
      String slowTick,
      int vmaCreates,
      int draws,
      int hudMask,
      long allocBytes,
      // GC pauses (stop-the-world) that ended during the frame; concurrent collector cycles are gcCycles
      int gcCount,
      int gcCycles,
      String context,
      int vkQueueSubmits,
      int vkSemWaits
   ) {
   }
}
