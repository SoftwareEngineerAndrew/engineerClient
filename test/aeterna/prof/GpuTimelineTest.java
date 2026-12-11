package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import org.junit.jupiter.api.Test;

// P1 probe: GPU ticks land on nanoTime through the calibration (any offset between the clocks, any QPC rate), and each frame's
// delays are split into the right metrics and the waited / not waited classes.
class GpuTimelineTest {
   // a world where nanoTime = 100 * QPC + 7 ms and GPU ticks run at 1.25 ns from their own origin
   private static final long OFFSET_NS = 7_000_000L;
   private static final double GPU_NS_PER_TICK = 1.25;
   private static final long GPU_ORIGIN_NS = 3_000_000_000L;

   private static long qpcAt(long trueNs) {
      return (trueNs - OFFSET_NS) / 100L;
   }

   private static long gpuAt(long trueNs) {
      return Math.round((trueNs - GPU_ORIGIN_NS) / GPU_NS_PER_TICK);
   }

   private static void calibrateAt(long trueNs, long bracketNs) {
      GpuTimeline.calSample(trueNs - bracketNs / 2, trueNs + bracketNs / 2, gpuAt(trueNs), qpcAt(trueNs), 0L);
   }

   private static void calibrated() {
      GpuTimeline.resetForTest(GPU_NS_PER_TICK);
      long t = 10_000_000_000L;
      calibrateAt(t, 40_000L);
      calibrateAt(t + 600_000_000L, 2_000L); // tightest bracket: the reference
      calibrateAt(t + 1_500_000_000L, 30_000L); // past the 1 s baseline: rate known
   }

   @Test
   void gpuTicksMapOntoNanoTimeWithinTheReferenceBracket() {
      calibrated();
      long event = 11_700_000_000L;
      long mapped = GpuTimeline.toNanosForTest(gpuAt(event));
      assertTrue(Math.abs(mapped - event) <= 1_000L, "mapped " + mapped + " vs " + event);
   }

   @Test
   void noRateBeforeTheBaselineMeansFramesCountAsUncalibrated() {
      GpuTimeline.resetForTest(GPU_NS_PER_TICK);
      calibrateAt(10_000_000_000L, 2_000L);
      GpuTimeline.record(1_000L, 2_000L, 3_000L, 0L, 0L, 0L, 0L, gpuAt(10_000_010_000L), gpuAt(10_000_200_000L));
      long[] n = new long[GpuTimeline.ACC_LEN];
      GpuTimeline.snapshot(n);
      assertEquals(1L, n[GpuTimeline.K_UNCALIBRATED]);
   }

   @Test
   void aWaitedFrameIsSplitIntoItsDelays() {
      calibrated();
      long h = 12_000_000_000L; // hand-off
      long qs0 = h + 90_000L;   // worker busy 90 us (presenting the previous frame)
      long qs1 = qs0 + 27_000L;
      long gb = qs1 + 40_000L;  // GPU starts 40 us later
      long ge = gb + 211_000L;
      long w0 = ge - 130_000L;  // render thread starts waiting 130 us before the GPU finishes
      long w1 = ge + 8_000L;    // and wakes 8 us after
      GpuTimeline.record(h, qs0, qs1, qs1 + 1_000L, qs1 + 92_000L, w0, w1, gpuAt(gb), gpuAt(ge));
      // a frame the render thread never waited on
      GpuTimeline.record(h + 500_000L, h + 501_000L, h + 520_000L, 0L, 0L, 0L, 0L, gpuAt(h + 530_000L), gpuAt(h + 700_000L));
      long[] n = new long[GpuTimeline.ACC_LEN];
      long[] z = new long[GpuTimeline.ACC_LEN];
      GpuTimeline.snapshot(n);
      int w = GpuTimeline.C_WAITED;
      assertEquals(90.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_WORKER_DELAY), 0.001);
      assertEquals(27.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_SUBMIT_CALL), 0.001);
      assertEquals(40.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_GPU_QUEUE), 1.0);
      assertEquals(211.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_GPU_SPAN), 0.01);
      assertEquals(8.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_WAKE), 1.0);
      assertEquals(130.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_EARLY), 1.0);
      assertEquals(138.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_WAIT), 0.001);
      assertEquals(91.0, GpuTimeline.avgUs(n, z, w, GpuTimeline.M_PRESENT_CALL), 0.001);
      assertEquals(1.0, GpuTimeline.avgUs(n, z, GpuTimeline.C_NOT_WAITED, GpuTimeline.M_WORKER_DELAY), 0.001);
      assertTrue(Double.isNaN(GpuTimeline.avgUs(n, z, GpuTimeline.C_NOT_WAITED, GpuTimeline.M_WAIT)), "no wait in a not-waited frame");
      assertEquals(1L, n[GpuTimeline.K_NO_PRESENT]);
      String json = GpuTimeline.toJson(n, z);
      assertTrue(json.contains("\"waited\":{\"workerDelay\":{\"n\":1,\"avgUs\":90.000"), json);
   }

   @Test
   void inputLatencyRunsFromTheEventStampToTheFrameBecomingVisible() {
      calibrated();
      long h = 13_000_000_000L;
      long move = h - 400_000L;   // mouse moved 400 us before the hand-off
      long press = h - 300_000L;
      long consume = h - 350_000L; // pollEvents of this frame
      long ge = h + 300_000L;
      long pr1 = h + 250_000L;    // present ended before the GPU: visible = GPU end
      GpuTimeline.record(h, h + 1_000L, h + 20_000L, h + 21_000L, pr1, 0L, 0L, gpuAt(h + 60_000L), gpuAt(ge), move, press, 0L, consume);
      long[] n = new long[GpuTimeline.ACC_LEN];
      long[] z = new long[GpuTimeline.ACC_LEN];
      GpuTimeline.snapshot(n);
      int c = GpuTimeline.C_ALL;
      assertEquals(700.0, GpuTimeline.avgUs(n, z, c, GpuTimeline.M_MOVE_VIS), 1.0);
      assertEquals(600.0, GpuTimeline.avgUs(n, z, c, GpuTimeline.M_BUTTON_VIS), 1.0);
      assertTrue(Double.isNaN(GpuTimeline.avgUs(n, z, c, GpuTimeline.M_KEY_VIS)));
      assertEquals(50.0, GpuTimeline.avgUs(n, z, c, GpuTimeline.M_IN_AGE), 0.001, "consume - earliest event");
   }

   @Test
   void sdlClockOffsetComesFromTheTightestBracket() {
      GpuTimeline.resetForTest(GPU_NS_PER_TICK);
      // SDL ticks = nanoTime - 5 s; a loose read first, then a tight one
      GpuTimeline.sdlSample(20_000_000_000L, 20_000_090_000L, 15_000_010_000L);
      GpuTimeline.sdlSample(21_000_000_000L, 21_000_000_400L, 16_000_000_200L);
      GpuTimeline.onInputForTest(GpuTimeline.IN_KEY, 16_000_500_000L);
      assertEquals(21_000_500_000L, GpuTimeline.sdlToNanosForTest(16_000_500_000L));
   }
}
