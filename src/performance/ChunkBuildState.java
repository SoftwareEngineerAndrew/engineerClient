package com.engineerclient.performance;

import java.util.List;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;
import org.jspecify.annotations.Nullable;

/**
 * State of the Chunk Build engine (Sodium RenderSectionManager / ChunkJob* hooks). Session totals never reset; render thread
 * unless marked otherwise.
 *
 * Late-latch (C1-1): Sodium waits for this frame's blocking set (last frame's ONE_FRAME rebuilds + this frame's ZERO_FRAMES
 * tasks) inside updateChunks. With the latch, an unfinished set is waited for later in the same frame, right before block-entity
 * extraction (the build hides behind entity extraction); the latch then uploads the results and refreshes the render lists the
 * way finalizeRenderLists would have, and entities the visibility test dropped on section state the latch changed are tested
 * again. Same frame as Sodium's ONE_FRAME, never later. Off = Sodium's own wait.
 */
public final class ChunkBuildState {
   private ChunkBuildState() {}

   // --- switches (client tick, ChunkBuildEngine)
   public static volatile boolean engineOn = true;
   public static volatile boolean latchEnabled = true;

   // --- waits. Kinds: latch (blocking set at the latch), head (Sodium's point: latch off, set already complete, Iris shadow pass),
   // immediate (updateChunksImmediately), missed (an armed latch that never ran, waited at the next updateChunks: tripwire).
   public static final int KIND_LATCH = 0;
   public static final int KIND_HEAD = 1;
   public static final int KIND_IMMEDIATE = 2;
   public static final int KIND_MISSED = 3;
   public static final String[] KIND_NAMES = {"latch", "head", "immediate", "missed"};
   public static final long[] waits = new long[4];
   public static final long[] waitJobs = new long[4];
   public static final long[] waitNanos = new long[4];
   public static final long[] waitMaxNanos = new long[4];
   public static final long[] blockedWaits = new long[4];
   public static long lastStolenNanos;

   // --- late-latch. Sites: where an armed latch ran.
   public static final int SITE_EXTRACT = 0;
   public static final int SITE_RENDER = 1;
   public static final int SITE_HEAD = 2;
   public static final String[] SITE_NAMES = {"extract", "render", "nextFrame"};
   public static final long[] latchRuns = new long[3];
   public static long latchArmed;
   // sets still running when Sodium would have waited / still running at the latch
   public static long latchHeadPending;
   public static long latchBlocked;
   // estimated stall at Sodium's point, measured stall at the latch, the difference (hidden behind extraction)
   public static long latchWouldWaitNanos;
   public static long latchWaitNanos;
   public static long latchHiddenNanos;
   public static long latchHiddenMax;
   public static long latchRelists;
   public static long latchWalks;
   public static long latchFlippedSections;
   // armed right now by some RenderSectionManager (gate for the LevelExtractor hooks)
   public static boolean anyArmed;
   public static @Nullable Thread renderThread;

   // --- entity recheck after the latch
   public static long recheckFrames;
   public static long recheckCandidates;
   public static long recheckRecovered;

   // --- exact permits (C1-3)
   public static long signalsConsumer;
   public static long signalsCancelledUnstarted;
   public static long signalsCancelledReturn;
   public static long signalsClaimLost;
   public static long tripOverRelease;     // must stay 0
   public static long tripStalls;          // must stay 0
   public static long tripUnsignalledExit; // must stay 0
   private static long overReleaseLogged;
   private static long stallLogged;
   private static long unsignalledLogged;

   // --- dungeon pre-mesh: sections of the dungeon grid in mask-culled columns (Sodium never builds those) are meshed once in a
   // dungeon, so a door never opens onto unmeshed rooms. Idle lane (C1-2): the jobs run only when Sodium's own queue is empty.
   public static volatile boolean premeshEnabled = true;
   public static volatile boolean premeshIdleLane = true;
   // client event sync: dungeon clear (not boss) + switch on; combined with CullState.graphMask into premeshActive
   public static volatile boolean premeshAllowed;
   public static volatile boolean premeshActive;
   public static long premeshFullScans;
   public static long premeshEnqueued;
   public static long premeshSubmitted;
   public static long premeshAlreadyDone;
   public static long premeshBudgetStops;
   public static long premeshDepthStops;
   public static long premeshSkippedImportant;
   public static long premeshSkippedKept;
   public static int premeshQueued;
   public static int premeshPendingAtScan;
   public static long premeshResults;
   public static long premeshLatencyNanos;
   public static long premeshLatencyMaxNanos;
   public static long premeshDirtyRebuilds;
   // C1-4: pre-mesh results in mask-culled columns whose graph-dirty bit was dropped
   public static long premeshGraphDirtySkipped;
   // ...raised again by ChunkBuildManagerMixin itself once the mask grew past the first drop
   public static long premeshGraphDirtyRaised;
   public static long idleRouted;
   public static long idlePromoted;
   public static int idleQueuedNow;
   // render thread: the next ChunkJobQueue.add goes to the idle lane or front-of-line server-block lane
   public static boolean routeIdle;
   public static boolean routeServerBlock;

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
   // the fallback is armed only once both epoch hooks have run (a skipped hook would otherwise leave it on all session)
   public static volatile boolean passStartHooked;
   public static boolean passConsumeHooked;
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
      return graphSkipEnabled && !graphSkipShadow && com.engineerclient.culling.CullState.graphMask != null;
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

   public static boolean onRenderThread() {
      return Thread.currentThread() == renderThread;
   }

   // Chunk Build HUD shown (client tick) or the profiler recording: the per-frame list count and reveal scans have a reader
   public static volatile boolean overlayOn;

   public static boolean telemetry() {
      return overlayOn || io.github.aeterna.prof.AeternaProfiler.active;
   }

   public static boolean staleFallbackArmed() {
      return staleFallbackEnabled && passStartHooked && passConsumeHooked;
   }

   // Iris shadow pass: Sodium's own wait, no pre-mesh
   public static boolean shadowPass() {
      return IrisShadow.PRESENT && IrisShadow.active();
   }

   // ===================================================================== exact permits

   // Every job of the set has signalled (permits are exact: one per submitted job).
   public static boolean complete(ChunkJobCollector collector) {
      ChunkJobCollectorAccess a = (ChunkJobCollectorAccess)(Object)collector;
      return a.ec$semaphore().availablePermits() >= a.ec$submitted().size();
   }

   public static int jobs(ChunkJobCollector collector) {
      return ((ChunkJobCollectorAccess)(Object)collector).ec$submitted().size();
   }

   // Consumer path (onJobFinished): true = this exit owes the permit.
   public static boolean claimOnResult(ChunkJobSignal job) {
      if (job.ec$claimSignal()) {
         signalsConsumer++;
         return true;
      }
      signalsClaimLost++;
      return false;
   }

   // RenderSection.delete / ChunkBuilder.shutdown cancelled a job that had not started: it never reaches its consumer.
   public static void onCancelledUnstarted(ChunkJobSignal job) {
      ChunkJobCollector c = job.ec$collector();
      if (c == null) {
         return;
      }
      if (job.ec$claimSignal()) {
         signalsCancelledUnstarted++;
         release(c);
      } else {
         signalsClaimLost++;
      }
   }

   // execute() returned. Cancelled and unsignalled = skipped or the task returned null: no consumer call. Not cancelled and
   // unsignalled = an exit we do not know: released (no hang) and logged.
   public static void onExecuteReturn(ChunkJobSignal job, boolean cancelled) {
      ChunkJobCollector c = job.ec$collector();
      if (c == null || job.ec$signalled() || !job.ec$claimSignal()) {
         return;
      }
      release(c);
      if (cancelled) {
         signalsCancelledReturn++;
      } else {
         tripUnsignalledExit++;
         if (Long.bitCount(++unsignalledLogged) == 1) {
            io.github.aeterna.Aeterna.LOG.error("[CHUNKBUILD][PERMIT_TRIP] kind=unsignalledExit count={} job={}", tripUnsignalledExit, job);
         }
      }
   }

   private static void release(ChunkJobCollector c) {
      ChunkJobCollectorAccess a = (ChunkJobCollectorAccess)(Object)c;
      a.ec$semaphore().release(1);
      if (!onRenderThread()) {
         a.ec$noteWorkerSignal(System.nanoTime());
      }
   }

   // Sodium's awaitCompletion (steal every job not started and not cancelled, then one permit per submitted job), timed per kind.
   // The acquire is sliced by Tunables.chunkBuildStallLogMs only to log a stall; it never gives up. Returns the time spent (ns).
   public static long await(ChunkJobCollector collector, ChunkBuilder builder, int kind) {
      ChunkJobCollectorAccess a = (ChunkJobCollectorAccess)(Object)collector;
      List<ChunkJob> submitted = a.ec$submitted();
      int n = submitted.size();
      lastStolenNanos = 0L;
      if (n == 0) {
         return 0L;
      }
      long t0 = System.nanoTime();
      Semaphore sem = a.ec$semaphore();
      boolean blocked = sem.availablePermits() < n;
      long stolen = 0L;
      for (int i = 0; i < n; i++) {
         ChunkJob job = submitted.get(i);
         if (!job.isStarted() && !job.isCancelled()) {
            long s = System.nanoTime();
            builder.tryStealTask(job);
            stolen += System.nanoTime() - s;
         }
      }
      if (sem.availablePermits() > n) {
         overRelease(collector, sem.availablePermits(), n);
      }
      acquire(sem, n, collector);
      long dt = System.nanoTime() - t0;
      waits[kind]++;
      waitJobs[kind] += n;
      waitNanos[kind] += dt;
      lastStolenNanos = stolen;
      if (dt > waitMaxNanos[kind]) {
         waitMaxNanos[kind] = dt;
      }
      if (blocked) {
         blockedWaits[kind]++;
      }
      return dt;
   }

   private static void acquire(Semaphore sem, int n, ChunkJobCollector collector) {
      boolean interrupted = false;
      long sliceMs = Math.max(1L, io.github.aeterna.Tunables.chunkBuildStallLogMs);
      long t0 = System.nanoTime();
      while (true) {
         try {
            if (sem.tryAcquire(n, sliceMs, TimeUnit.MILLISECONDS)) {
               break;
            }
         } catch (InterruptedException e) {
            interrupted = true;
            continue;
         }
         tripStalls++;
         if (Long.bitCount(++stallLogged) == 1) {
            io.github.aeterna.Aeterna.LOG.error("[CHUNKBUILD][PERMIT_STALL] waitedMs={} permits={} need={} jobs={} count={}",
               (System.nanoTime() - t0) / 1_000_000L, sem.availablePermits(), n, describeJobs(collector), tripStalls);
         }
      }
      if (interrupted) {
         Thread.currentThread().interrupt();
      }
   }

   private static void overRelease(ChunkJobCollector collector, int permits, int jobs) {
      tripOverRelease++;
      if (Long.bitCount(++overReleaseLogged) == 1) {
         io.github.aeterna.Aeterna.LOG.error("[CHUNKBUILD][PERMIT_TRIP] kind=overRelease permits={} jobs={} count={} detail={}",
            permits, jobs, tripOverRelease, describeJobs(collector));
      }
   }

   // s=started c=cancelled g=signalled
   static String describeJobs(ChunkJobCollector collector) {
      List<ChunkJob> submitted = ((ChunkJobCollectorAccess)(Object)collector).ec$submitted();
      StringBuilder sb = new StringBuilder();
      int n = Math.min(submitted.size(), 32);
      for (int i = 0; i < n; i++) {
         ChunkJob j = submitted.get(i);
         sb.append(j.isStarted() ? 's' : '-').append(j.isCancelled() ? 'c' : '-');
         sb.append(j instanceof ChunkJobSignal s && s.ec$signalled() ? 'g' : '-').append(' ');
      }
      if (submitted.size() > n) {
         sb.append("... ").append(submitted.size() - n).append(" more");
      }
      return sb.toString();
   }

   // ===================================================================== late-latch accounting

   // wouldWait (estimate) = Sodium's stall: it steals the same not-started jobs and otherwise waits for the last worker signal.
   public static void noteLatch(int site, long headNs, boolean headPending, long lastWorkerSignalNs, boolean latchPending, long waited) {
      latchRuns[site]++;
      long wouldWait = 0L;
      if (headPending) {
         latchHeadPending++;
         wouldWait = Math.max(lastWorkerSignalNs > headNs ? lastWorkerSignalNs - headNs : 0L, lastStolenNanos);
      }
      if (latchPending) {
         latchBlocked++;
      }
      long hidden = Math.max(0L, wouldWait - waited);
      latchWouldWaitNanos += wouldWait;
      latchWaitNanos += waited;
      latchHiddenNanos += hidden;
      if (hidden > latchHiddenMax) {
         latchHiddenMax = hidden;
      }
   }

   // RenderSectionManager.finalizeRenderLists' choice with the state after the latch's uploads: TREE = readRenderListFromTree,
   // WALK = renderOutOfGraph, KEEP = lists stay. syncRender is the value finalizeRenderLists got this frame (getShouldRenderSync
   // is stateful: never asked twice).
   public static final int LIST_KEEP = 0;
   public static final int LIST_TREE = 1;
   public static final int LIST_WALK = 2;

   public static int listDecision(boolean updateImmediately, boolean syncRender, boolean needsGraphUpdate, boolean needsRenderListUpdate) {
      if (updateImmediately || syncRender && (needsGraphUpdate || needsRenderListUpdate)) {
         return LIST_WALK;
      }
      return needsRenderListUpdate ? LIST_TREE : LIST_KEEP;
   }

   // A result changed what an entity visibility test reads for its section: built / geometry / block entities / sprites flags,
   // or a cull-tree patch (changes bit 2).
   public static boolean entityStateFlipped(int prevFlags, int newFlags, int changes) {
      return (prevFlags & 15) != (newFlags & 15) || (changes & 2) != 0;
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
