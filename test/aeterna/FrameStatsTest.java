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
      // 999 frames at 1 ms + 1 frame at 10 ms = 1000 frames total
      for (int i = 0; i < 999; i++) {
         now += 1_000_000L;
         FrameStats.recordFrameAt(now);
      }
      now += 10_000_000L;
      FrameStats.recordFrameAt(now);

      FrameStats.recompute(now);
      // 0.1% of 1000 = 1 slowest frame (10 ms) -> 100 FPS
      assertEquals(100, FrameStats.getLow01Fps());
      // 1% of 1000 = 10 slowest frames (9 * 1ms + 1 * 10ms = 19ms -> 1.9ms avg -> 526 FPS)
      assertEquals(526, FrameStats.getLow1Fps());
      // Avg: 1000 frames / 1009 ms = 991 FPS
      assertEquals(991, FrameStats.getAvgFps());
   }

   @Test
   void handlesRingBufferWraparoundBeyondCapacity() {
      long now = 10_000_000_000L;
      FrameStats.recordFrameAt(now);
      // 10,000 frames at 0.4 ms (total 4s <= 5s window, wraps 8192 capacity)
      for (int i = 0; i < 9999; i++) {
         now += 400_000L;
         FrameStats.recordFrameAt(now);
      }
      // Make last frame 2 ms
      now += 2_000_000L;
      FrameStats.recordFrameAt(now);

      FrameStats.recompute(now);
      // k01 = ceil(8192 * 0.001) = 9 frames: 1x 2ms + 8x 0.4ms = 5.2ms / 9 -> 1731 FPS
      assertEquals(1731, FrameStats.getLow01Fps());
      assertEquals(2499, FrameStats.getAvgFps());
   }

   @Test
   void evictsHitchesOlderThanFiveSeconds() {
      long now = 1_000_000_000L;
      FrameStats.recordFrameAt(now);
      // Early 50 ms hitch
      now += 50_000_000L;
      FrameStats.recordFrameAt(now);
      // Follow with 5.1 seconds of steady 1 ms frames
      for (int i = 0; i < 5100; i++) {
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
