package io.github.aeterna.prof;

import java.util.Arrays;

/**
 * Per-frame Render-thread primitive counters for /aeterna prof.
 * All fields are owned exclusively by the Render thread; zero heap allocations.
 */
public final class ProfCounters {
   // Per-pass-bucket counters (indexed by ProfPassBucket 0..COUNT-1)
   public final int[] drawCalls = new int[ProfPassBucket.COUNT];
   public final int[] instancedDraws = new int[ProfPassBucket.COUNT];
   public final int[] multiDraws = new int[ProfPassBucket.COUNT];
   public final int[] indirectDraws = new int[ProfPassBucket.COUNT];
   public final long[] vertices = new long[ProfPassBucket.COUNT];
   public final long[] indices = new long[ProfPassBucket.COUNT];
   public final int[] pipelineBinds = new int[ProfPassBucket.COUNT];
   public final int[] uniformWrites = new int[ProfPassBucket.COUNT];
   public final int[] textureBinds = new int[ProfPassBucket.COUNT];
   public final int[] scissorChanges = new int[ProfPassBucket.COUNT];
   public final int[] renderPassOpens = new int[ProfPassBucket.COUNT];
   public final long[] cpuPassSubmitNs = new long[ProfPassBucket.COUNT];
   public final long[] gpuPassNs = new long[ProfPassBucket.COUNT];

   // GPU memory & sync counters for the current frame
   public int vmaBufferCreates;
   public long vmaBufferCreateNs;
   public long vmaBufferBytes;
   public int stagingUploads;
   public long stagingUploadBytes;
   public long vkWaitSemaphoresNs;
   public long vkAcquireNextImageNs;
   public long vkQueueSubmitNs;
   public long vkQueuePresentNs;
   public long presentBlitNs;
   // vkQueueSubmit2 calls and real vkWaitSemaphores calls this frame (from DriverStats deltas)
   public int vkQueueSubmits;
   public int vkSemWaits;
   // First 8 buffer creates of the frame (label + bytes) so worst frames name what was allocated.
   public static final int MAX_FRAME_VMA = 8;
   public final String[] vmaLabels = new String[MAX_FRAME_VMA];
   public final long[] vmaLabelBytes = new long[MAX_FRAME_VMA];
   public int vmaLabelCount;
   // Slowest main-thread packet handler of the frame (class ref only; named when a worst frame is recorded).
   public long slowPacketNs;
   public @org.jspecify.annotations.Nullable Class<?> slowPacketClass;
   public int packetsHandled;
   // Slowest timed tick handler (bus listener or fabric client tick callback) of the frame, and all timed handlers' sum.
   public long slowTickNs;
   public @org.jspecify.annotations.Nullable Class<?> slowTickClass;
   public long tickHandlersNs;

   // Exclusive CPU phase timings for the current frame (sum <= frameDurationNs)
   public long tickNs;
   public long pollEventsNs;
   public long extractWorldNs;
   public long extractGuiNs;
   public long worldSubmitNs;
   public long hudCaptureNs;
   public long guiRenderNs;
   public long presentWaitNs;
   public long presentSubmitNs;
   public int hudRebuiltMask;

   // Active pass tracking
   public int activeBucket = ProfPassBucket.OTHER_PASSES;
   public long activePassStartNs;

   public void resetFrame() {
      Arrays.fill(drawCalls, 0);
      Arrays.fill(instancedDraws, 0);
      Arrays.fill(multiDraws, 0);
      Arrays.fill(indirectDraws, 0);
      Arrays.fill(vertices, 0L);
      Arrays.fill(indices, 0L);
      Arrays.fill(pipelineBinds, 0);
      Arrays.fill(uniformWrites, 0);
      Arrays.fill(textureBinds, 0);
      Arrays.fill(scissorChanges, 0);
      Arrays.fill(renderPassOpens, 0);
      Arrays.fill(cpuPassSubmitNs, 0L);
      Arrays.fill(gpuPassNs, 0L);

      vmaBufferCreates = 0;
      vmaBufferCreateNs = 0L;
      vmaBufferBytes = 0L;
      stagingUploads = 0;
      stagingUploadBytes = 0L;
      vkWaitSemaphoresNs = 0L;
      vkAcquireNextImageNs = 0L;
      vkQueueSubmitNs = 0L;
      vkQueuePresentNs = 0L;
      presentBlitNs = 0L;
      vkQueueSubmits = 0;
      vkSemWaits = 0;
      vmaLabelCount = 0;
      slowPacketNs = 0L;
      slowPacketClass = null;
      packetsHandled = 0;
      slowTickNs = 0L;
      slowTickClass = null;
      tickHandlersNs = 0L;

      tickNs = 0L;
      pollEventsNs = 0L;
      extractWorldNs = 0L;
      extractGuiNs = 0L;
      worldSubmitNs = 0L;
      hudCaptureNs = 0L;
      guiRenderNs = 0L;
      presentWaitNs = 0L;
      presentSubmitNs = 0L;
      hudRebuiltMask = 0;

      activeBucket = ProfPassBucket.OTHER_PASSES;
      activePassStartNs = 0L;
   }

   public int totalDraws() {
      int sum = 0;
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         sum += drawCalls[i];
      }
      return sum;
   }

   public long totalVertices() {
      long sum = 0L;
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         sum += vertices[i];
      }
      return sum;
   }
}
