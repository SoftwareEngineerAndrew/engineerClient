package io.github.aeterna;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class FrameStatsTest {
   @BeforeEach
   void reset() {
      FrameStats.clear();
      FrameStats.trackingActive = false;
   }

   @Test
   void computesExactLow1AndLow01AndAvgFps() {
      long now = 1_000_000_000L;
      FrameStats.recordFrameAt(now);
      // 999 x 1ms + 1 x 10ms = 1000 frames
      for (int i = 0; i < 999; i++) {
         now += 1_000_000L;
         FrameStats.recordFrameAt(now);
      }
      now += 10_000_000L;
      FrameStats.recordFrameAt(now);

      FrameStats.recompute(now);
      // 0.1% of 1000 = 1 slowest (10ms) -> 100 FPS
      assertEquals(100, FrameStats.getLow01Fps());
      // 1% = 10 slowest (9x1 + 10 = 19ms -> 1.9ms avg -> 526 FPS)
      assertEquals(526, FrameStats.getLow1Fps());
      // avg 1000 / 1009ms = 991 FPS
      assertEquals(991, FrameStats.getAvgFps());
   }

   @Test
   void handlesRingBufferWraparoundBeyondCapacity() {
      long now = 10_000_000_000L;
      FrameStats.recordFrameAt(now);
      // 10,000 x 0.4ms (4s <= 5s window, wraps 8192 capacity)
      for (int i = 0; i < 9999; i++) {
         now += 400_000L;
         FrameStats.recordFrameAt(now);
      }
      now += 2_000_000L;
      FrameStats.recordFrameAt(now);

      FrameStats.recompute(now);
      // k01 = ceil(8192*0.001) = 9: 2ms + 8x0.4 = 5.2ms/9 -> 1731 FPS
      assertEquals(1731, FrameStats.getLow01Fps());
      assertEquals(2499, FrameStats.getAvgFps());
   }

   @Test
   void evictsHitchesOlderThanFiveSeconds() {
      long now = 1_000_000_000L;
      FrameStats.recordFrameAt(now);
      now += 50_000_000L; // early 50ms hitch
      FrameStats.recordFrameAt(now);
      for (int i = 0; i < 5100; i++) { // then 5.1s steady 1ms -> hitch evicted
         now += 1_000_000L;
         FrameStats.recordFrameAt(now);
      }

      FrameStats.recompute(now);
      assertEquals(1000, FrameStats.getLow01Fps());
      assertEquals(1000, FrameStats.getLow1Fps());
      assertEquals(1000, FrameStats.getAvgFps());
   }

   @Test
   void clearResetsAllStatsToZero() {
      long now = 1_000_000_000L;
      FrameStats.recordFrameAt(now);
      now += 2_000_000L;
      FrameStats.recordFrameAt(now);
      FrameStats.recompute(now);
      assertEquals(500, FrameStats.getAvgFps());

      FrameStats.clear();
      assertEquals(0, FrameStats.getAvgFps());
      assertEquals(0, FrameStats.getLow1Fps());
      assertEquals(0, FrameStats.getLow01Fps());
   }
}
