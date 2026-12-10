package io.github.aeterna.terrain;

import io.github.aeterna.Tunables;
import java.util.Locale;

/**
 * Switches, counters and reason names of the terrain multi-draw-indirect path (project K). No Sodium / RenderPearl types here, so
 * the module, HUD and profiler can read it without loading Sodium classes. Everything is written and read on the render thread
 * (= client thread); counters are monotonic session totals, consumers diff them.
 */
public final class TerrainDrawStats {
   private TerrainDrawStats() {
   }

   // --- switches (TerrainDraw module, client tick)
   /** A/B: true = one multi-draw-indirect per pass (new), false = Sodium's per-region draws (old). */
   public static volatile boolean mdiEnabled = true;
   /** Shadow verification: every this many frames each MDI pass is re-derived from Sodium's batches and compared (0 = off). */
   /** Terrain Draw module on: off = the render hooks return Sodium's behaviour without counting. */
   public static volatile boolean hooksOn = true;
   public static volatile int shadowEveryFrames = Tunables.DEF_TERRAIN_SHADOW_EVERY_FRAMES;
   public static volatile int logLinesPerSecond = Tunables.DEF_TERRAIN_LOG_LINES_PER_SECOND;
   /** Iris shader pack active (module, per tick): its pipelines replace Sodium's; the old path runs. */
   public static volatile boolean irisActive;
   /**
    * A/B (audit P1): true = MDI draws straight from Sodium's own indirect ring (stable region slots = Sodium's region ids, a region
    * table written once per region, a per-pass camera/time push constant; no per-frame command copy). False = the copy encoding (the
    * previous MDI: commands copied into our ring + per-pass region pages). Needs Sodium's VK_INDIRECT backend; otherwise copy runs.
    */
   public static volatile boolean directEnabled = true;
   /** Audit P3: GPU timestamps around every terrain layer draw (switch; active only while the HUD shows or a prof session runs). */
   public static volatile boolean gpuTimingEnabled = true;
   public static volatile boolean gpuTimingActive;

   // --- passes: Sodium's DefaultTerrainRenderPasses index (SOLID, CUTOUT, TRANSLUCENT)
   public static final int PASSES = 3;
   public static final String[] PASS_NAMES = {"solid", "cutout", "translucent"};

   // --- fallback reasons (pass drawn by Sodium's original code); index 0 is the switch (a choice, not a failure)
   public static final int R_OFF = 0;
   public static final int R_GL_BACKEND = 1;
   public static final int R_DEVICE = 2;
   public static final int R_DEVICE_HINT = 3;
   public static final int R_IRIS = 4;
   public static final int R_FOREIGN_PIPELINE = 5;
   public static final int R_NO_SHADER_SOURCE = 6;
   public static final int R_SHADER_PATCH = 7;
   public static final int R_COMPILING = 8;
   public static final int R_PIPELINE_FAILED = 9;
   public static final int R_BATCH_TYPE = 10;
   public static final int R_NO_SHARED_INDEX = 11;
   public static final int R_OFF_THREAD = 12;
   public static final int R_EXCEPTION = 13;
   public static final int R_DISABLED_BY_TRIPWIRE = 14;
   public static final int R_TIME_OVERFLOW = 15;
   // audit B1-B3 + P1 (direct encoding): every reason below is decided before the first draw of the pass (whole pass on Sodium's path)
   public static final int R_PIPELINE_EXCEPTION = 16; // B1: deriving / starting the twin's compile threw (entry failed until reload)
   public static final int R_NO_REGION_INDEX = 17; // B3: indexed translucent region without its index buffer
   public static final int R_INVALID_BINDING = 18; // B2: a buffer/texture/pipeline the pass would bind is null, closed or lacks its usage
   public static final int R_DIRECT_CONTEXT = 19; // Sodium's draw context is not VK_INDIRECT or its ring view is gone
   public static final int R_DIRECT_NOT_PREPARED = 20; // a batch was not copied into Sodium's ring by this frame's prepare()
   public static final int R_DIRECT_REGION_ID = 21; // region has no Sodium id (or one beyond the texel-buffer minimum)
   public static final int R_DIRECT_STAMP = 22; // a batch's firstInstance is not its region id
   public static final int R_DIRECT_TABLE = 23; // region table missing / entry not owned by this region
   public static final int R_DIRECT_RING_RANGE = 24; // a batch's slice of Sodium's ring is out of range / misaligned
   public static final int REASONS = 25;
   public static final String[] REASON_NAMES = {
      "off", "glBackend", "deviceFeatures", "deviceMdiHint", "iris", "foreignPipeline", "noShaderSource", "shaderPatch", "compiling",
      "pipelineFailed", "batchType", "noSharedIndex", "offThread", "exception", "tripwireDisabled", "timeOverflow",
      "pipelineException", "noRegionIndex", "invalidBinding", "directContext", "directNotPrepared", "directRegionId", "directStamp",
      "directTable", "directRingRange"
   };

   // --- draw modes (audit P3 GPU timing): who drew a terrain layer call
   public static final int M_SODIUM = 0;
   public static final int M_COPY = 1;
   public static final int M_DIRECT = 2;
   public static final int MODES = 3;
   public static final String[] MODE_NAMES = {"sodium", "mdiCopy", "mdiDirect"};

   // --- group split causes (a new multi-draw inside one pass)
   public static final int S_GEOMETRY = TerrainMdiEncoding.SPLIT_GEOMETRY;
   public static final int S_INDEX = TerrainMdiEncoding.SPLIT_INDEX;
   public static final int S_PAGE = TerrainMdiEncoding.SPLIT_PAGE;
   public static final int S_DRAW_LIMIT = TerrainMdiEncoding.SPLIT_DRAW_LIMIT;
   public static final int S_RING_GAP = TerrainMdiEncoding.SPLIT_RING_GAP;
   public static final int SPLITS = 5;
   public static final String[] SPLIT_NAMES = {"geometryArena", "indexArena", "regionPage", "maxDrawCount", "sodiumRingGap"};

   // --- per pass counters [PASSES]
   public static final long[] mdiPasses = new long[PASSES];
   public static final long[] mdiDraws = new long[PASSES]; // drawIndexedIndirect calls
   public static final long[] mdiCommands = new long[PASSES]; // indirect commands (= Sodium's per-region commands)
   public static final long[] mdiRegions = new long[PASSES];
   public static final long[] mdiBinds = new long[PASSES]; // setPipeline + setUniform + setIndexBuffer + setVertexBuffer
   public static final long[] mdiNs = new long[PASSES];
   public static final long[] mdiPageWrites = new long[PASSES];
   public static final long[] oldPasses = new long[PASSES];
   public static final long[] oldDraws = new long[PASSES]; // MultiDrawBatch.draw calls (one per region)
   public static final long[] oldCommands = new long[PASSES];
   public static final long[] oldBinds = new long[PASSES]; // pipeline + 4 uniforms + index + per region vertex/push(/index)
   public static final long[] oldNs = new long[PASSES];
   public static final long[] emptyPasses = new long[PASSES];
   public static final long[] fallbacks = new long[REASONS];
   public static final long[][] fallbacksByPass = new long[PASSES][REASONS];
   public static final long[] splits = new long[SPLITS];
   // audit P1: the direct-encoding subset of the mdi* counters above
   public static final long[] directPasses = new long[PASSES];
   public static final long[] directDraws = new long[PASSES];
   public static final long[] directNs = new long[PASSES];
   // audit P3: GPU timestamps per mode per pass (ns summed over harvested samples)
   public static final long[][] gpuNs = new long[MODES][PASSES];
   public static final long[][] gpuSamples = new long[MODES][PASSES];

   // --- ring / pipelines / shadow / tripwires
   public static long ringGrows;
   public static long ringBytes;
   public static long ringRotations;
   public static long ringMaxFrameBytes;
   public static long framesWithoutRotate;
   public static long pipelinesDerived;
   public static long compilesStarted;
   public static long compilesDone;
   public static long compilesFailed;
   public static long compileNsMax;
   public static long compileNsTotal;
   public static long pipelineCacheSwaps;
   public static long shadowChecks;
   public static long shadowCommands;
   public static long shadowMismatches;
   public static long shadowNs;
   public static long exceptions;
   public static long logSuppressed;
   // B1: twin pipeline creation threw; B5: twin found by content after Sodium rebuilt an identical pipeline object
   public static long pipelineExceptions;
   public static long pipelineIdentityRebinds;
   // B2: a draw call threw after earlier draws of the same pass were issued (pre-validation missed something): tripwire, and Sodium
   // resumed the pass from the first region MDI had not drawn (draws of earlier regions suppressed, so nothing blends twice)
   public static long midPassFailures;
   public static long resumedSuppressedDraws;
   public static long partialRegionRedraws;
   public static String lastInvalidBinding = "-";
   // P1 direct encoding: region table (one 16-byte entry per Sodium region id, written when a region first draws with that id), stamps
   public static long tableWrites;
   public static long tableGrows;
   public static long tableRebases;
   public static long tableSyncFailures;
   public static long tableEntriesLive;
   public static long stampWrites;
   public static long stampRestamps;
   public static long prepareEpochs;
   public static long directShadowChecks;
   public static long directShadowMismatches;
   public static long directUnavailablePasses; // direct wanted, backend has no indirect ring (VK_MULTIDRAW): copy encoding ran
   // B6: renderer teardown / disconnect cleanup
   public static long rendererDeletes;
   public static long disconnectFrees;
   // P3
   public static long gpuDropped; // harvest found no value (GPU behind) or the pool read failed
   public static long gpuOverflow; // more layer draws in a frame than Tunables.terrainGpuTimerPairs
   public static long gpuPoolCreates;
   public static String gpuStatus = "not started";
   public static boolean tripwireDisabled;
   // the tripwire clears only when its cause is gone (renderer rebuilt, resources reloaded, device capabilities changed), never on a toggle
   public static long tripwireTrips;
   public static long tripwireClears;
   public static String tripwireLastClear = "-";
   public static String capabilities = "not probed yet (first terrain pass)";
   public static String lastShadowMismatch = "-";
   public static String lastException = "-";

   // --- per-frame peaks (renderer resets at rotation)
   public static int lastFrameMdiDraws;
   public static int lastFrameOldDraws;

   private static int logBudget;
   private static long logWindowNs;

   /** Rate limit for structured log lines (Tunables.terrainLogLinesPerSecond, guessed). */
   public static boolean logAllowed() {
      long now = System.nanoTime();
      if (now - logWindowNs >= 1_000_000_000L) {
         logWindowNs = now;
         logBudget = 0;
      }
      if (logBudget < logLinesPerSecond) {
         logBudget++;
         return true;
      }
      logSuppressed++;
      return false;
   }

   public static void noteFallback(int pass, int reason) {
      fallbacks[reason]++;
      fallbacksByPass[pass][reason]++;
   }

   public static long sum(long[] a) {
      long s = 0L;
      for (long v : a) {
         s += v;
      }
      return s;
   }

   /** Session totals for the prof section: name -> value, flattened. */
   public static String[] counterNames() {
      String[] base = {
         "ringGrows", "ringBytes", "ringRotations", "ringMaxFrameBytes", "framesWithoutRotate", "pipelinesDerived", "compilesStarted",
         "compilesDone", "compilesFailed", "compileNsTotal", "pipelineCacheSwaps", "shadowChecks", "shadowCommands", "shadowMismatches",
         "shadowNs", "exceptions", "logSuppressed",
         // audit B1-B6 / P1 / P3
         "pipelineExceptions", "pipelineIdentityRebinds", "midPassFailures", "resumedSuppressedDraws", "partialRegionRedraws",
         "tableWrites", "tableGrows", "tableRebases", "tableSyncFailures", "tableEntriesLive", "stampWrites", "stampRestamps",
         "prepareEpochs", "directShadowChecks", "directShadowMismatches", "directUnavailablePasses", "rendererDeletes", "disconnectFrees",
         "gpuDropped", "gpuOverflow", "gpuPoolCreates"
      };
      return base;
   }

   public static long[] counterValues() {
      return new long[]{
         ringGrows, ringBytes, ringRotations, ringMaxFrameBytes, framesWithoutRotate, pipelinesDerived, compilesStarted, compilesDone,
         compilesFailed, compileNsTotal, pipelineCacheSwaps, shadowChecks, shadowCommands, shadowMismatches, shadowNs, exceptions, logSuppressed,
         pipelineExceptions, pipelineIdentityRebinds, midPassFailures, resumedSuppressedDraws, partialRegionRedraws,
         tableWrites, tableGrows, tableRebases, tableSyncFailures, tableEntriesLive, stampWrites, stampRestamps,
         prepareEpochs, directShadowChecks, directShadowMismatches, directUnavailablePasses, rendererDeletes, disconnectFrees,
         gpuDropped, gpuOverflow, gpuPoolCreates
      };
   }

   /** Average GPU microseconds of one layer draw over ns/sample deltas (0 when no sample). */
   public static double gpuUs(long ns, long samples) {
      return samples <= 0L ? 0.0 : ns / 1000.0 / samples;
   }

   public static String describeConfig() {
      return String.format(Locale.ROOT,
         "mdi %s direct %s gpuTiming %s(%s) | shadow every %df | ring init %d KB grow x%.2f | log %d/s | page %d slots (VK min UBO 16 KiB) | gpu pairs/frame %d",
         mdiEnabled ? "on" : "OFF", directEnabled ? "on" : "OFF", gpuTimingEnabled ? "on" : "OFF", gpuTimingActive ? "active" : "idle",
         shadowEveryFrames, Tunables.terrainMdiRingInitialKb, Tunables.terrainMdiRingGrowFactor, logLinesPerSecond,
         TerrainMdiEncoding.SLOTS_PER_PAGE, Tunables.terrainGpuTimerPairs);
   }
}
