package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import org.junit.jupiter.api.Test;

// Prof session helpers: GC pauses vs concurrent cycles (worst-frame "gc" must mean a pause, per the GEMINI.md triage rule),
// per-window frame-time spread, thread grouping, settings value formatting, and the source wiring of the new window fields.
final class ProfStatsTest {
   @Test
   void gcBeansSplitIntoPausesAndConcurrentCycles() {
      for (String pause : new String[]{"ZGC Minor Pauses", "ZGC Major Pauses", "ZGC Pauses", "Shenandoah Pauses", "G1 Young Generation",
         "G1 Old Generation", "PS Scavenge", "PS MarkSweep", "Copy", "MarkSweepCompact"}) {
         assertFalse(ProfStats.isConcurrentGcBean(pause), pause);
      }
      for (String cycle : new String[]{"ZGC Minor Cycles", "ZGC Major Cycles", "ZGC Cycles", "Shenandoah Cycles", "G1 Concurrent GC"}) {
         assertTrue(ProfStats.isConcurrentGcBean(cycle), cycle);
      }
   }

   @Test
   void windowStatsAreNearestRankPercentilesMaxAndPopulationStdev() {
      long[] v = new long[100];
      for (int i = 0; i < 100; i++) {
         v[i] = (100 - i) * 1000L;
      }
      double[] st = ProfStats.windowStats(v, 100);
      assertEquals(50_000.0, st[0]);
      assertEquals(99_000.0, st[1]);
      assertEquals(100_000.0, st[2]);
      // population SD of 1..100 (x1000) = sqrt((100^2 - 1) / 12) * 1000
      assertEquals(Math.sqrt((100.0 * 100.0 - 1.0) / 12.0) * 1000.0, st[3], 1e-6);
      assertArrayEquals(new double[4], ProfStats.windowStats(new long[8], 0));
      // only the first n entries count
      long[] w = {5L, 1L, 9L, 1_000_000L};
      double[] s3 = ProfStats.windowStats(w, 3);
      assertEquals(5.0, s3[0]);
      assertEquals(9.0, s3[2]);
   }

   @Test
   void threadGroupsCollapseNumbers() {
      assertEquals("Worker-Main-#", ProfThreads.group("Worker-Main-12"));
      assertEquals("Chunk Render Task Executor #", ProfThreads.group("Chunk Render Task Executor 3"));
      assertEquals("Render thread", ProfThreads.group("Render thread"));
   }

   @Test
   void settingValuesFormatAsJson() {
      assertEquals("true", ProfSettings.json(Boolean.TRUE));
      assertEquals("500", ProfSettings.json(500));
      assertEquals("0.250000", ProfSettings.json(0.25));
      assertEquals("null", ProfSettings.json(Double.NaN));
      assertEquals("null", ProfSettings.json(null));
      assertEquals("\"a\\\"b\"", ProfSettings.json("a\"b"));
      assertEquals("\"SECONDS\"", ProfSettings.json(java.util.concurrent.TimeUnit.SECONDS));
   }

   @Test
   void guessedJfrNumbersAreOnTheOverlayTextAndInTheTunablesJson() {
      String d = io.github.aeterna.Tunables.describeProf();
      assertTrue(d.contains("native " + io.github.aeterna.Tunables.profJfrNativeMs + "ms"), d);
      assertTrue(d.contains("safepoint>=" + io.github.aeterna.Tunables.profJfrSafepointMs + "ms"), d);
      assertTrue(d.contains("threadStats " + io.github.aeterna.Tunables.profJfrThreadStatsMs + "ms"), d);
      String j = io.github.aeterna.Tunables.toJson();
      for (String k : new String[]{"\"profJfr\": ", "\"profJfrNativeMs\": ", "\"profJfrSafepointMs\": ", "\"profJfrThreadStatsMs\": "}) {
         assertTrue(j.contains(k), k);
      }
   }

   @Test
   void profilerWiresTheNewWindowFieldsAndSummarySections() throws IOException {
      String src = Files.readString(Path.of("src/aeterna/prof/AeternaProfiler.java"), StandardCharsets.UTF_8);
      for (String needle : new String[]{"\\\"p99Ms\\\"", "\\\"jitterMs\\\"", "\\\"coreUs\\\"", "\\\"gpuPassUs\\\"", "\\\"ctxGroup\\\"", "\\\"gcPauses\\\"",
         "\\\"gcCycles\\\"", "\\\"schemaVersion\\\": 3", "\\\"provenance\\\"", "\\\"threadsFile\\\"", "\\\"allocKBPerFrame\\\"", "ProfSettings.poll(tSec)",
         "ProfThreads.sample(tSec)", "ProfSettings.start()", "ProfThreads.start()", "ProfThreads.stopNow()"}) {
         assertTrue(src.contains(needle), needle);
      }
      // per-frame GC split: worst frames get pauses and cycles separately
      assertTrue(src.contains("RING.recordFrame(frameIndex, durationNs, COUNTERS, PHASES, frameAlloc, framePauses, frameCycles,"));
      // the window cap counts win lines only (thread lines would otherwise halve it)
      assertTrue(src.contains("if (windowWinLines >= windowLineCap) {"));
   }
}
