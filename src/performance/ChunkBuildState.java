package com.engineerclient.performance;

import java.util.List;
import java.util.concurrent.Semaphore;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;

/**
 * Render-thread state of the Chunk Build engine (Sodium RenderSectionManager hooks): the display-refresh deadline for
 * Sodium's ONE_FRAME "important" rebuilds (lever/door/chest/ghost-block changes next to the player), every chunk-build wait's
 * timing, and the dungeon pre-mesh / graph-skip counters. Session totals never reset (HUD rates and prof deltas are taken by
 * ChunkBuildEngine); written on the render thread, read by the HUD on the same thread.
 *
 * Deadline: Sodium waits for last frame's important rebuilds at the start of the next frame, i.e. one frame. At ~2,000 FPS a
 * frame is ~0.5 ms and a mesh ~2 ms, so every such change blocked the render thread. What the player sees only changes at the
 * monitor's refresh, so the rebuild only has to be in the last frame presented before the next refresh after it was
 * submitted: deadline = submit time + refresh period (measured: the window's display mode refresh rate, read every client
 * tick). A frame waits only when the next frame would start past the deadline (now + last frame interval >= deadline).
 * Without a refresh rate (0 / unknown display) the old one-frame wait is used and counted.
 */
public final class ChunkBuildState {
   private ChunkBuildState() {}

   // --- switches (written on the client tick by ChunkBuildEngine)
   public static volatile boolean deadlineEnabled = true;
   // measured refresh period of the window's display (ns); 0 = unknown -> one-frame fallback
   public static volatile long refreshPeriodNs;
   public static volatile float refreshHz;

   // --- frame interval (render thread): time between updateChunks calls, the prediction of when the next frame starts
   private static long lastUpdateNs;
   public static long lastFrameIntervalNs;

   // --- wait counters (render thread). Kinds: deferred (a carried ONE_FRAME set at its deadline), legacy (deadline off: Sodium's
   // one-frame wait), zero (Sodium's ZERO_FRAMES / this-frame set), immediate (updateChunksImmediately).
   public static final int KIND_DEFERRED = 0;
   public static final int KIND_LEGACY = 1;
   public static final int KIND_ZERO = 2;
   public static final int KIND_IMMEDIATE = 3;
   public static final String[] KIND_NAMES = {"deferred", "legacy", "zeroFrame", "immediate"};
   public static final long[] waits = new long[4];
   public static final long[] waitJobs = new long[4];
   public static final long[] waitNanos = new long[4];
   public static final long[] waitMaxNanos = new long[4];
   // waits that actually blocked (> 0 jobs still running when the wait began)
   public static final long[] blockedWaits = new long[4];

   // deadline outcomes of carried ONE_FRAME sets
   public static long carriedSets;
   public static long carriedJobs;
   public static long onTime;          // finished before its deadline, never waited on
   public static long deadlineWaits;   // had to block at its deadline
   public static long lateWaits;       // blocking ran past the deadline (the refresh was missed anyway)
   public static long fallbackNoRefresh; // carried sets handled with the one-frame fallback (no refresh rate)
   public static long cancelledJobsSkipped; // cancelled jobs a wait did not wait for (they never signal: Sodium would hang)
   public static int pendingSets;      // carried sets in flight right now
   public static int pendingPeak;

   // --- dungeon pre-mesh: every section of the dungeon grid (CullMask's chunk columns x the level's section range) is meshed
   // at low priority (after Sodium's own build tasks, inside its budgets) once in a dungeon, so a door never opens onto
   // unmeshed rooms. ChunkCulling still prunes hidden rooms from the graph walk (traversal cost) and the render lists.
   public static volatile boolean premeshEnabled = true;
   // written on the client tick: in a dungeon clear (not boss) with the switch on
   public static volatile boolean premeshActive;
   public static long premeshFullScans;
   public static long premeshEnqueued;
   public static long premeshSubmitted;
   public static long premeshAlreadyDone;
   public static long premeshBudgetStops;
   public static int premeshQueued;
   public static int premeshPendingAtScan;
   public static long premeshResults;
   public static long premeshLatencyNanos;
   public static long premeshLatencyMaxNanos;

   // --- room reveal tracking (CullState growth: door opened / mask removed): frames until every newly kept section is meshed
   public static long reveals;
   public static long revealFramesUnmeshed;   // frames drawn after a reveal while some newly kept section had no mesh (target 0)
   public static long revealUnmeshedSections; // sum over those frames
   public static long revealFramesStaleMesh;  // frames where a newly kept section was meshed but had a rebuild pending
   public static int revealLastUnmeshed;      // unmeshed sections at the reveal's first frame
   public static long revealsClean;           // reveals whose first frame already had every section meshed

   // --- stale graph after a reveal: Sodium's last graph pass pruned the revealed rooms; until a pass that started after the
   // reveal is consumed, the frame's lists come from Sodium's frustum walk (renderOutOfGraph) instead of the stale tree.
   public static volatile boolean staleFallbackEnabled = true;
   public static volatile long passStartEpoch; // CullState.maskEpoch read by the async cull thread when its pass started
   public static long staleFallbackFrames;

   // --- graph-skip experiment (default off): while a dungeon mask is active, no occlusion-graph pass; the lists come from the
   // frustum walk over built sections filtered to kept columns. Shadow: graph runs, and each list built from it is compared
   // with what the frustum walk would list.
   public static volatile boolean graphSkipEnabled = false;
   public static volatile boolean graphSkipShadow = false;
   public static long graphPassesRun;
   public static long graphPassesSkipped;
   public static long frustumWalks;
   public static int lastListSectionsGraph;
   public static int lastListSectionsFrustum;
   public static long shadowCompares;
   public static long shadowGraphOnly;    // listed by the graph, missed by the frustum walk (would vanish with the skip on)
   public static long shadowFrustumOnly;  // extra sections the frustum walk draws (occluded ones the graph dropped)
   public static long shadowBoth;
   public static int lastShadowGraphOnly;
   public static int lastShadowFrustumOnly;

   public static boolean graphSkipActive() {
      return graphSkipEnabled && !graphSkipShadow && com.engineerclient.culling.CullState.mask != null;
   }

   // Chunk columns of each dungeon tile (CullMask.chunks: a tile plus the gap column on each side), for reveal tracking.
   public static final int[] TILE_CX0 = new int[com.engineerclient.dungeonpack.pack.DungeonFrame.TILE_COUNT];
   public static final int[] TILE_CX1 = new int[com.engineerclient.dungeonpack.pack.DungeonFrame.TILE_COUNT];
   public static final int[] TILE_CZ0 = new int[com.engineerclient.dungeonpack.pack.DungeonFrame.TILE_COUNT];
   public static final int[] TILE_CZ1 = new int[com.engineerclient.dungeonpack.pack.DungeonFrame.TILE_COUNT];

   static {
      int n = com.engineerclient.dungeonpack.pack.DungeonFrame.TILES;
      for (int t = 0; t < n * n; t++) {
         TILE_CX0[t] = chunkLo(t % n);
         TILE_CX1[t] = chunkHi(t % n);
         TILE_CZ0[t] = chunkLo(t / n);
         TILE_CZ1[t] = chunkHi(t / n);
      }
   }

   static int chunkLo(int tile) {
      return Math.floorDiv(com.engineerclient.dungeonpack.pack.DungeonFrame.INSTANCE.tileMin(tile) - 1, 16);
   }

   static int chunkHi(int tile) {
      return Math.floorDiv(com.engineerclient.dungeonpack.pack.DungeonFrame.INSTANCE.tileMin(tile) + com.engineerclient.dungeonpack.pack.DungeonFrame.TILE_SIZE, 16);
   }

   // Dungeon grid chunk columns: [GRID_MIN, GRID_MIN + GRID_SPAN) on both axes (= CullMask.MIN / SPAN).
   public static final int GRID_MIN = chunkLo(0);
   public static final int GRID_SPAN = chunkHi(com.engineerclient.dungeonpack.pack.DungeonFrame.TILES - 1) - GRID_MIN + 1;

   public static boolean inGrid(int cx, int cz) {
      return cx >= GRID_MIN && cx < GRID_MIN + GRID_SPAN && cz >= GRID_MIN && cz < GRID_MIN + GRID_SPAN;
   }

   public static void frameStart(long now) {
      if (lastUpdateNs != 0L) {
         lastFrameIntervalNs = now - lastUpdateNs;
      }
      lastUpdateNs = now;
   }

   // Refresh period (ns) of a display refresh rate; 0 when the rate is unknown (SDL reports 0) or not a number.
   public static long periodFor(float hz) {
      return hz > 0.0F && Float.isFinite(hz) ? Math.round(1.0E9 / hz) : 0L;
   }

   // Deadline of a set submitted at submitNs; the old one-frame behaviour (due on the next frame) when no refresh is known.
   public static long deadlineFor(long submitNs) {
      long p = refreshPeriodNs;
      return p > 0L ? submitNs + p : submitNs;
   }

   // The frame starting now must include the set: the next frame would start at or after its deadline.
   public static boolean due(long now, long deadline) {
      return now + lastFrameIntervalNs >= deadline;
   }

   // Every job of the set that can still signal has signalled (cancelled jobs never do; see await).
   public static boolean complete(ChunkJobCollector collector) {
      ChunkJobCollectorAccess a = (ChunkJobCollectorAccess)(Object)collector;
      return a.ec$semaphore().availablePermits() >= signalling(a.ec$submitted());
   }

   public static int jobs(ChunkJobCollector collector) {
      return ((ChunkJobCollectorAccess)(Object)collector).ec$submitted().size();
   }

   // Sodium's awaitCompletion, minus its hang: it acquires one permit per submitted job, but a job cancelled by
   // RenderSection.delete before it started never runs its consumer (no permit). Cancellation only happens on this (render)
   // thread, so the set of cancelled jobs cannot change while we block: wait for exactly the jobs that will signal.
   public static void await(ChunkJobCollector collector, ChunkBuilder builder, int kind) {
      ChunkJobCollectorAccess a = (ChunkJobCollectorAccess)(Object)collector;
      List<ChunkJob> submitted = a.ec$submitted();
      int n = submitted.size();
      if (n == 0) {
         return;
      }
      long t0 = System.nanoTime();
      Semaphore sem = a.ec$semaphore();
      int need = 0;
      int cancelled = 0;
      for (int i = 0; i < n; i++) {
         ChunkJob job = submitted.get(i);
         if (job.isCancelled()) {
            // started-then-cancelled jobs may or may not signal: not waited for either way
            cancelled++;
            continue;
         }
         need++;
         if (!job.isStarted()) {
            builder.tryStealTask(job);
         }
      }
      boolean blocked = sem.availablePermits() < need;
      sem.acquireUninterruptibly(need);
      long dt = System.nanoTime() - t0;
      waits[kind]++;
      waitJobs[kind] += n;
      waitNanos[kind] += dt;
      if (dt > waitMaxNanos[kind]) {
         waitMaxNanos[kind] = dt;
      }
      if (blocked) {
         blockedWaits[kind]++;
      }
      if (cancelled > 0) {
         cancelledJobsSkipped += cancelled;
      }
   }

   private static int signalling(List<ChunkJob> submitted) {
      int need = 0;
      for (int i = 0, n = submitted.size(); i < n; i++) {
         if (!submitted.get(i).isCancelled()) {
            need++;
         }
      }
      return need;
   }

   public static long totalWaitNanos() {
      long s = 0L;
      for (long v : waitNanos) {
         s += v;
      }
      return s;
   }

   public static long totalBlockedWaits() {
      long s = 0L;
      for (long v : blockedWaits) {
         s += v;
      }
      return s;
   }
}
