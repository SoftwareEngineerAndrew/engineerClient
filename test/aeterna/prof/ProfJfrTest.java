package io.github.aeterna.prof;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import io.github.aeterna.Tunables;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

// The whole JFR side-recording headless: start -> work on this thread (as the "render thread") -> stop -> dump -> summary.
// The summary is built with String.format; a wrong argument would only fail at runtime and lose the file, so it is parsed here.
final class ProfJfrTest {
   @Test
   void recordingSummarizesEverySectionAsValidJson(@TempDir Path dir) throws Exception {
      boolean jfr = Tunables.profJfr;
      int threadStats = Tunables.profJfrThreadStatsMs;
      int startTop = Tunables.profJfrTop;
      int nativeMs = Tunables.profJfrNativeMs;
      Tunables.profJfr = true;
      // several periodic totals inside the short run, so this thread's allocation shows up
      Tunables.profJfrThreadStatsMs = 100;
      try {
         ProfJfr.start();
         // a setting changed mid-session: the recording and its summary keep the values it started with
         Tunables.profJfrTop = 1;
         Tunables.profJfrNativeMs = 999;
         Path blob = dir.resolve("blob.bin");
         Files.write(blob, new byte[1 << 20]);
         List<byte[]> keep = new ArrayList<>();
         long sink = 0L;
         long end = System.nanoTime() + 1_500_000_000L;
         while (System.nanoTime() < end) {
            byte[] b = new byte[4096];
            sink += b.length;
            if (keep.size() < 2000) {
               keep.add(b);
            } else {
               keep.set((int)(sink / 4096 % 2000), b);
            }
            // native time on this thread (file reads stay in native code, unlike sleep)
            if (sink % (64L << 20) == 0L) {
               sink += Files.readAllBytes(blob).length;
            }
         }
         Path jfrFile = dir.resolve("t.jfr");
         Path summary = dir.resolve("t.jfr-summary.json");
         assertTrue(ProfJfr.stopSync(jfrFile, summary, 1.5));
         assertTrue(Files.size(jfrFile) > 0L);
         // kept for inspection (what each section holds on this JVM)
         Files.createDirectories(Path.of("build"));
         Files.copy(summary, Path.of("build/prof-jfr-test-summary.json"), java.nio.file.StandardCopyOption.REPLACE_EXISTING);
         JsonObject o = JsonParser.parseString(Files.readString(summary, StandardCharsets.UTF_8)).getAsJsonObject();
         assertEquals(2, o.get("schemaVersion").getAsInt());
         for (String top : new String[]{"vmOperations", "renderNativeSelf", "renderNativeApp", "nativeByThread", "allocationStallThreads",
            "allocationStallSites", "deoptimizations", "threadAllocations"}) {
            JsonObject t = o.getAsJsonObject(top);
            assertTrue(t != null && t.has("total") && t.get("top").isJsonArray(), top);
         }
         assertTrue(o.getAsJsonObject("renderNative").has("samples"));
         assertTrue(o.getAsJsonObject("allocationStalls").has("count"));
         assertTrue(o.getAsJsonObject("safepointSync").get("events").isJsonArray());
         JsonObject cfg = o.getAsJsonObject("config");
         assertEquals(nativeMs, cfg.get("nativePeriodMs").getAsInt());
         assertEquals(Tunables.profJfrSafepointMs, cfg.get("safepointMinMs").getAsInt());
         assertEquals(100, cfg.get("threadStatsPeriodMs").getAsInt());
         assertEquals(startTop, cfg.get("top").getAsInt());
         assertEquals(Tunables.profJfrStackDepth, cfg.get("stackKeyDepth").getAsInt());
         assertEquals(Tunables.profJfrExecutionMs, cfg.get("executionPeriodMs").getAsInt());
         assertEquals(Tunables.profJfrAllocPerSec + "/s", cfg.get("allocationThrottle").getAsString());
         assertEquals(Tunables.profJfrLockMs, cfg.get("lockThresholdMs").getAsInt());
         assertEquals(Tunables.profJfrParkMs, cfg.get("parkThresholdMs").getAsInt());
         assertEquals(Tunables.profJfrCompileMs, cfg.get("compileThresholdMs").getAsInt());
         assertEquals(Tunables.profJfrVmOpMs, cfg.get("vmOpThresholdMs").getAsInt());
         // this thread allocated ~GBs: its periodic totals must show it
         String me = Thread.currentThread().getName();
         boolean found = false;
         JsonArray allocTop = o.getAsJsonObject("threadAllocations").getAsJsonArray("top");
         for (JsonElement e : allocTop) {
            JsonObject row = e.getAsJsonObject();
            if (row.get("key").getAsString().equals(me)) {
               found = row.get("bytes").getAsLong() > (1L << 20);
            }
         }
         assertTrue(found, "threadAllocations misses " + me + ": " + allocTop);
         assertTrue(keep.size() > 0 && sink > 0L);
      } finally {
         Tunables.profJfr = jfr;
         Tunables.profJfrThreadStatsMs = threadStats;
         Tunables.profJfrTop = startTop;
         Tunables.profJfrNativeMs = nativeMs;
      }
   }

   @Test
   void offSwitchRecordsNothingAndSaysWhy(@TempDir Path dir) throws Exception {
      boolean jfr = Tunables.profJfr;
      Tunables.profJfr = false;
      try {
         ProfJfr.start();
         assertFalse(ProfJfr.stopSync(dir.resolve("off.jfr"), dir.resolve("off.json"), 0.1));
         String status = ProfJfr.stopAsync(dir.resolve("off.jfr"), dir.resolve("off.json"), 0.1, () -> {});
         assertTrue(status.contains("\"available\": false") && status.contains("Prof JFR"), status);
         assertFalse(Files.exists(dir.resolve("off.jfr")));
      } finally {
         Tunables.profJfr = jfr;
      }
   }
}
