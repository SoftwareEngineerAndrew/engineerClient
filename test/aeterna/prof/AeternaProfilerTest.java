package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.*;

import java.util.OptionalLong;
import org.junit.jupiter.api.Test;

class AeternaProfilerTest {
   @Test
   void histogramPercentilesAndCountsExactOver100kFrames() {
      FrameRecordRing ring = new FrameRecordRing();
      ProfCounters c = new ProfCounters();
      // 99,000 frames at 0.50 ms, 900 frames at 2.50 ms, 90 frames at 6.00 ms, 10 frames at 50.00 ms (overflow)
      for (int i = 0; i < 99_000; i++) {
         ring.recordFrame(i, 500_000L, c, 1024L, "none|DungeonClear", "none|5|DungeonClear");
      }
      for (int i = 0; i < 900; i++) {
         ring.recordFrame(99_000 + i, 2_500_000L, c, 2048L, "none|DungeonClear", "none|5|DungeonClear");
      }
      for (int i = 0; i < 90; i++) {
         ring.recordFrame(99_900 + i, 6_000_000L, c, 4096L, "none|DungeonClear", "none|5|DungeonClear");
      }
      for (int i = 0; i < 10; i++) {
         ring.recordFrame(99_990 + i, 50_000_000L, c, 8192L, "none|DungeonClear", "none|5|DungeonClear");
      }

      assertEquals(100_000L, ring.totalFrames());
      assertEquals(1_000L, ring.all().ge2msCount());
      assertEquals(100L, ring.all().ge5msCount());
      assertEquals(10L, ring.all().ge10msCount());
      assertEquals(10L, ring.all().ge16msCount());
      assertEquals(0.50, ring.percentileMs(50.0), 0.02);
      assertEquals(0.50, ring.percentileMs(95.0), 0.02);
      assertEquals(0.50, ring.percentileMs(99.0), 0.02);
      assertEquals(6.00, ring.percentileMs(99.95), 0.02);
      assertEquals(50.00, ring.maxMs(), 0.01);
      assertEquals(FrameRecordRing.MAX_WORST_FRAMES, ring.worstFrames.size());
      assertEquals(50_000_000L, ring.worstFrames.get(0).durationNs());
   }

   @Test
   void unfocusedFramesStayOutOfTheHeadlineDistribution() {
      FrameRecordRing ring = new FrameRecordRing();
      ProfCounters c = new ProfCounters();
      for (int i = 0; i < 9_000; i++) {
         ring.recordFrame(i, 500_000L, c, null, 0L, 0, 0, "none|DungeonClear", "none|5|DungeonClear", true);
      }
      // alt-tabbed on the pause screen: vanilla caps it at 60 fps
      for (int i = 0; i < 1_000; i++) {
         ring.recordFrame(9_000 + i, 16_670_000L, c, null, 0L, 0, 0, "PauseScreen|DungeonClear", "PauseScreen|5|DungeonClear", false);
      }
      assertEquals(10_000L, ring.all().frames());
      assertEquals(9_000L, ring.focused().frames());
      assertEquals(1_000L, ring.all().ge16msCount());
      assertEquals(0L, ring.focused().ge16msCount());
      assertEquals(0.50, ring.focused().percentileMs(99.9), 0.02);
      assertEquals(16.67, ring.all().percentileMs(99.9), 0.02);
   }

   @Test
   void gpuTimestampAccumulationHandlesPartialAvailabilityAndNegativeWrap() {
      OptionalLong[] vals = new OptionalLong[] {
         OptionalLong.of(1000L), OptionalLong.of(2000L), // +1000 ticks -> 500 ns at 0.5 ns/tick
         OptionalLong.of(3000L), OptionalLong.empty(),   // unavailable -> skipped cleanly
         OptionalLong.of(5000L), OptionalLong.of(4000L), // negative wrap -> skipped cleanly
         OptionalLong.of(6000L), OptionalLong.of(6400L)  // +400 ticks -> 200 ns
      };
      int[] buckets = new int[] {
         ProfPassBucket.TERRAIN_SOLID,
         ProfPassBucket.SKY,
         ProfPassBucket.PARTICLES,
         ProfPassBucket.TERRAIN_SOLID
      };
      long[] out = new long[ProfPassBucket.COUNT];
      long total = GpuTimestampRing.accumulateTicks(vals, buckets, 4, 0.5, out);
      assertEquals(700L, total);
      assertEquals(700L, out[ProfPassBucket.TERRAIN_SOLID]);
      assertEquals(0L, out[ProfPassBucket.SKY]);
      assertEquals(0L, out[ProfPassBucket.PARTICLES]);
   }

   @Test
   void passBucketClassificationCoversCorePasses() {
      assertEquals(ProfPassBucket.GUI_HUD_BLIT, ProfPassBucket.classify("GUI"));
      assertEquals(ProfPassBucket.TERRAIN_SOLID, ProfPassBucket.classify("Terrain solid"));
      assertEquals(ProfPassBucket.TERRAIN_TRANSLUCENT, ProfPassBucket.classify("Translucent terrain"));
      assertEquals(ProfPassBucket.SKY, ProfPassBucket.classify("Sky pass"));
      assertEquals(ProfPassBucket.PARTICLES, ProfPassBucket.classify("Particles"));
      assertEquals(ProfPassBucket.ENTITIES_AND_FEATURES, ProfPassBucket.classify("Entities"));
      assertEquals(ProfPassBucket.AETERNA_RETAINED_WORLD, ProfPassBucket.classify("Aeterna retained"));
      assertEquals(ProfPassBucket.OTHER_PASSES, ProfPassBucket.classify(null));
   }
}
