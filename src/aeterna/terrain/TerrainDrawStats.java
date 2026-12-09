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
   public static volatile int shadowEveryFrames = Tunables.DEF_TERRAIN_SHADOW_EVERY_FRAMES;
   public static volatile int logLinesPerSecond = Tunables.DEF_TERRAIN_LOG_LINES_PER_SECOND;
   /** Iris shader pack active (module, per tick): its pipelines replace Sodium's; the old path runs. */
   public static volatile boolean irisActive;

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
   public static final int REASONS = 16;
   public static final String[] REASON_NAMES = {
      "off", "glBackend", "deviceFeatures", "deviceMdiHint", "iris", "foreignPipeline", "noShaderSource", "shaderPatch", "compiling",
      "pipelineFailed", "batchType", "noSharedIndex", "offThread", "exception", "tripwireDisabled", "timeOverflow"
   };

   // --- group split causes (a new multi-draw inside one pass)
   public static final int S_GEOMETRY = TerrainMdiEncoding.SPLIT_GEOMETRY;
   public static final int S_INDEX = TerrainMdiEncoding.SPLIT_INDEX;
   public static final int S_PAGE = TerrainMdiEncoding.SPLIT_PAGE;
   public static final int S_DRAW_LIMIT = TerrainMdiEncoding.SPLIT_DRAW_LIMIT;
   public static final int SPLITS = 4;
   public static final String[] SPLIT_NAMES = {"geometryArena", "indexArena", "regionPage", "maxDrawCount"};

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
   public static boolean tripwireDisabled;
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
         "shadowNs", "exceptions", "logSuppressed"
      };
      return base;
   }

   public static long[] counterValues() {
      return new long[]{
         ringGrows, ringBytes, ringRotations, ringMaxFrameBytes, framesWithoutRotate, pipelinesDerived, compilesStarted, compilesDone,
         compilesFailed, compileNsTotal, pipelineCacheSwaps, shadowChecks, shadowCommands, shadowMismatches, shadowNs, exceptions, logSuppressed
      };
   }

   public static String describeConfig() {
      return String.format(Locale.ROOT, "mdi %s | shadow every %df | ring init %d KB grow x%.2f | log %d/s | page %d slots (VK min UBO 16 KiB)",
         mdiEnabled ? "on" : "OFF", shadowEveryFrames, Tunables.terrainMdiRingInitialKb, Tunables.terrainMdiRingGrowFactor, logLinesPerSecond,
         TerrainMdiEncoding.SLOTS_PER_PAGE);
   }
}
