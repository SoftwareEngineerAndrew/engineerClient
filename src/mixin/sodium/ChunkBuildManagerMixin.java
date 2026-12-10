package com.engineerclient.mixin.sodium;

import com.engineerclient.culling.CullMask;
import com.engineerclient.culling.CullState;
import com.engineerclient.performance.BuilderLaneAccess;
import com.engineerclient.performance.ChunkBuildLatch;
import com.engineerclient.performance.ChunkBuildState;
import com.engineerclient.performance.ChunkJobCollectorAccess;
import com.engineerclient.performance.ChunkJobSignal;
import com.engineerclient.performance.IdleLaneAccess;
import com.engineerclient.performance.LatchAccess;
import com.engineerclient.performance.ServerBlockPromotion;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import it.unimi.dsi.fastutil.longs.Long2LongOpenHashMap;
import it.unimi.dsi.fastutil.longs.LongArrayFIFOQueue;
import it.unimi.dsi.fastutil.longs.LongOpenHashSet;
import java.util.ArrayList;
import java.util.Iterator;
import java.util.concurrent.ConcurrentLinkedDeque;
import net.caffeinemc.mods.sodium.client.SodiumClientMod;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkUpdateTypes;
import net.caffeinemc.mods.sodium.client.render.chunk.LocalSectionIndex;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSection;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.estimation.LimitedResourceBudget;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.estimation.UnlimitedResourceBudget;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.estimation.UploadResourceBudget;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkBuilder;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJob;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobCollector;
import net.caffeinemc.mods.sodium.client.render.chunk.compile.executor.ChunkJobResult;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderList;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.CoordinateSectionVisitor;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.SortedRenderLists;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.storage.SectionStorage;
import net.caffeinemc.mods.sodium.client.render.chunk.tree.RemovableMultiForest;
import net.caffeinemc.mods.sodium.client.render.viewport.Viewport;
import net.caffeinemc.mods.sodium.client.util.FogParameters;
import net.caffeinemc.mods.sodium.client.util.iterator.ByteIterator;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.SectionPos;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Chunk Build engine hooks on Sodium 0.9.4's RenderSectionManager (render thread). Per frame: zero-alloc @WrapWithCondition on the
// two awaitCompletion calls, scheduleAsyncWork and consumeCullTaskResults' endSafeReadPhase; @ModifyVariable /
// @ModifyExpressionValue on finalizeRenderLists; @ModifyReturnValue on updateWithResult (per result). Engine off = every hook
// returns Sodium's own behaviour after one flag read.
//  1. Late-latch (C1-1): an unfinished blocking set is not waited for in updateChunks; ChunkBuildLatchMixin (before block-entity
//     extraction) or SodiumRendererAccessMixin (before terrain) runs ec$latch: the same wait, the results uploaded, the render
//     lists refreshed as finalizeRenderLists would have.
//  2. Dungeon pre-mesh into the idle lane (C1-2), without dirtying the graph for culled columns (C1-4); reveal tracking;
//     stale-graph fallback after a reveal.
//  3. Graph-skip experiment (default off) + shadow comparison of graph vs frustum-walk lists.
@Pseudo
@Mixin(value = RenderSectionManager.class, remap = false)
public abstract class ChunkBuildManagerMixin implements LatchAccess {
   @Shadow(remap = false) @Final private ChunkBuilder builder;
   @Shadow(remap = false) @Final private SectionStorage renderSections;
   @Shadow(remap = false) @Final private RemovableMultiForest renderableSectionTree;
   @Shadow(remap = false) @Final public RenderRegionManager regions;
   @Shadow(remap = false) @Final private ClientLevel level;
   @Shadow(remap = false) @Final private ConcurrentLinkedDeque<ChunkJobResult<?>> buildResults;
   @Shadow(remap = false) private boolean needsGraphUpdate;
   @Shadow(remap = false) private boolean needsRenderListUpdate;
   @Shadow(remap = false) private boolean cameraChanged;
   @Shadow(remap = false) private SortedRenderLists renderLists;
   @Shadow(remap = false) private int frame;

   @Shadow(remap = false)
   private void submitSectionTask(ChunkJobCollector collector, RenderSection section, UploadResourceBudget uploadBudget) {
   }

   @Shadow(remap = false)
   private void submitSectionTask(ChunkJobCollector collector, RenderSection section, int updateType, UploadResourceBudget uploadBudget, boolean immediate) {
   }

   @Shadow(remap = false)
   private float getSearchDistance(FogParameters fogParameters) {
      return 0.0F;
   }

   @Shadow(remap = false)
   private void readRenderListFromTree(Viewport viewport, FogParameters fogParameters) {
   }

   @Shadow(remap = false)
   private void renderOutOfGraph(Viewport viewport, FogParameters fogParameters) {
   }

   @Shadow(remap = false)
   public abstract void processChunkBuilds(Viewport viewport, UniformBufferManager uniforms);

   @Shadow(remap = false)
   public abstract void tickVisibleRenders();

   @Shadow(remap = false)
   public abstract void scheduleRebuild(int x, int y, int z, boolean playerChanged);

   // --- 1. late-latch
   @Unique private @Nullable ChunkJobCollector ec$latchCollector;
   @Unique private boolean ec$latchArmed;
   @Unique private long ec$latchHeadNs;
   @Unique private boolean ec$latchHeadPending;
   @Unique private @Nullable Viewport ec$viewport;
   @Unique private @Nullable FogParameters ec$fog;
   @Unique private boolean ec$finalSync;
   @Unique private boolean ec$finalImmOriginal;
   @Unique private boolean ec$inLatch;
   @Unique private final LongOpenHashSet ec$flipped = new LongOpenHashSet();
   @Unique private long ec$missedLogged;
   @Unique private long ec$renderSiteLogged;

   // --- 2. pre-mesh queue (section keys), dedup set, in-flight submit times, sections changed while their job was in flight
   @Unique private final LongArrayFIFOQueue ec$premeshQueue = new LongArrayFIFOQueue();
   @Unique private final LongOpenHashSet ec$premeshQueued = new LongOpenHashSet();
   @Unique private final Long2LongOpenHashMap ec$premeshInFlight = new Long2LongOpenHashMap();
   @Unique private final LongOpenHashSet ec$premeshDirty = new LongOpenHashSet();
   @Unique private final ArrayList<ChunkJob> ec$scratchJobs = new ArrayList<>();
   @Unique private boolean ec$premeshWasActive;
   @Unique private long ec$consumedEpoch;
   // C1-4: a graph-dirty bit was dropped for a culled column; maskEpoch at the first drop not yet raised again
   @Unique private boolean ec$droppedDirtyPending;
   @Unique private long ec$droppedDirtyEpoch;
   @Unique private long ec$promotedEpoch = -1L;
   @Unique private long ec$kickedEpoch;
   @Unique private long ec$trackedGrowth;
   @Unique private long ec$trackTiles;
   @Unique private int ec$trackFrames;
   @Unique private long[] ec$serverBlockScratch = new long[64];

   // --- 3. shadow compare: lists built from the graph last frame, and the inputs to rebuild them by frustum walk
   @Unique private @Nullable SortedRenderLists ec$countedLists;
   @Unique private @Nullable Viewport ec$shadowViewport;
   @Unique private @Nullable FogParameters ec$shadowFog;
   @Unique private @Nullable SortedRenderLists ec$shadowLists;
   @Unique private @Nullable CullMask ec$shadowMask;
   @Unique private final LongOpenHashSet ec$shadowA = new LongOpenHashSet();
   @Unique private final LongOpenHashSet ec$shadowB = new LongOpenHashSet();

   // ===================================================================== 1. late-latch

   // An armed latch still pending at the next updateChunks never ran (extract threw / hook missing): waited now, a frame late.
   @Unique
   private void ec$catchUp() {
      if (!this.ec$latchArmed) {
         return;
      }
      if (Long.bitCount(++this.ec$missedLogged) == 1) {
         io.github.aeterna.Aeterna.LOG.error("[CHUNKBUILD][LATCH_MISSED] count={} (blocking set waited a frame late)", this.ec$missedLogged);
      }
      this.ec$latch(null, ChunkBuildState.SITE_HEAD);
   }

   @WrapWithCondition(
      method = "updateChunks",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;awaitCompletion(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkBuilder;)V",
         ordinal = 0
      ),
      remap = false
   )
   private boolean ec$awaitImmediate(ChunkJobCollector collector, ChunkBuilder builder) {
      this.ec$catchUp();
      if (!ChunkBuildState.engineOn) {
         return true;
      }
      ChunkBuildState.await(collector, builder, ChunkBuildState.KIND_IMMEDIATE);
      return false;
   }

   // Normal path: thisFrameBlockingCollector = last frame's ONE_FRAME set + this frame's ZERO_FRAMES tasks, right after
   // submitSectionTasks (pre-mesh submits here, after Sodium's deferred tasks). Armed for the latch only when it is unfinished.
   @WrapWithCondition(
      method = "updateChunks",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkJobCollector;awaitCompletion(Lnet/caffeinemc/mods/sodium/client/render/chunk/compile/executor/ChunkBuilder;)V",
         ordinal = 1
      ),
      remap = false
   )
   private boolean ec$awaitFrame(
      ChunkJobCollector collector, ChunkBuilder builder, @Local(ordinal = 2) ChunkJobCollector deferred, @Local LimitedResourceBudget budget
   ) {
      this.ec$catchUp();
      if (!ChunkBuildState.engineOn) {
         return true;
      }
      if (ChunkBuildState.renderThread == null) {
         ChunkBuildState.renderThread = Thread.currentThread();
      }
      boolean shadow = ChunkBuildState.shadowPass();
      if (!shadow) {
         this.ec$premesh(deferred, budget);
      }
      if (!ChunkBuildState.latchEnabled || shadow || ChunkBuildState.complete(collector)) {
         ChunkBuildState.await(collector, builder, ChunkBuildState.KIND_HEAD);
         return false;
      }
      this.ec$latchCollector = collector;
      this.ec$latchArmed = true;
      this.ec$latchHeadNs = System.nanoTime();
      this.ec$latchHeadPending = true;
      ChunkBuildState.latchArmed++;
      ChunkBuildState.anyArmed = true;
      ChunkBuildLatch.clearCulled();
      return false;
   }

   // getShouldRenderSync is stateful (camera step hysteresis): the latch reuses this frame's answer
   @ModifyExpressionValue(
      method = "finalizeRenderLists",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/occlusion/AsyncCameraTimingControl;getShouldRenderSync(Lnet/minecraft/client/Camera;)Z"
      ),
      remap = false
   )
   private boolean ec$captureSync(boolean sync) {
      this.ec$finalSync = sync;
      return sync;
   }

   @Override
   public boolean ec$latchArmed() {
      return this.ec$latchArmed;
   }

   @Override
   public void ec$latch(@Nullable UniformBufferManager uniforms, int site) {
      if (!this.ec$latchArmed) {
         return;
      }
      this.ec$latchArmed = false;
      ChunkBuildState.anyArmed = false;
      ChunkJobCollector c = this.ec$latchCollector;
      this.ec$latchCollector = null;
      this.ec$flipped.clear();
      if (c == null) {
         return;
      }
      boolean pending = !ChunkBuildState.complete(c);
      long waited = ChunkBuildState.await(c, this.builder, site == ChunkBuildState.SITE_HEAD ? ChunkBuildState.KIND_MISSED : ChunkBuildState.KIND_LATCH);
      ChunkBuildState.noteLatch(site, this.ec$latchHeadNs, this.ec$latchHeadPending, ((ChunkJobCollectorAccess)(Object)c).ec$lastWorkerSignalNs(), pending, waited);
      if (site == ChunkBuildState.SITE_HEAD) {
         // Sodium's processChunkBuilds right after this wait uploads the set
         return;
      }
      if (site == ChunkBuildState.SITE_RENDER && Long.bitCount(++this.ec$renderSiteLogged) == 1) {
         io.github.aeterna.Aeterna.LOG.warn("[CHUNKBUILD][LATCH_LATE] site=render count={} (extract-time latch did not run: this frame's block entities missed its results)",
            this.ec$renderSiteLogged);
      }
      Viewport viewport = this.ec$viewport;
      FogParameters fog = this.ec$fog;
      if (uniforms == null || viewport == null || fog == null || this.buildResults.isEmpty()) {
         return;
      }
      this.ec$inLatch = true;
      try {
         this.processChunkBuilds(viewport, uniforms);
      } finally {
         this.ec$inLatch = false;
      }
      ChunkBuildState.latchFlippedSections += this.ec$flipped.size();
      boolean imm = this.ec$effectiveImmediate(this.ec$finalImmOriginal, this.needsRenderListUpdate || this.cameraChanged, false);
      int decision = ChunkBuildState.listDecision(imm, this.ec$finalSync, this.needsGraphUpdate, this.needsRenderListUpdate);
      if (decision != ChunkBuildState.LIST_KEEP) {
         // a region's ChunkRenderList is reset only when its frame differs: a second build at finalizeRenderLists' frame lists
         // none of the regions that build already listed (their terrain is not drawn this frame)
         this.frame++;
      }
      if (decision == ChunkBuildState.LIST_TREE) {
         this.readRenderListFromTree(viewport, fog);
         ChunkBuildState.latchRelists++;
      } else if (decision == ChunkBuildState.LIST_WALK) {
         this.renderOutOfGraph(viewport, fog);
         ChunkBuildState.latchWalks++;
      }
      this.needsRenderListUpdate = false;
      // animated sprites of the (possibly new) visible sections, as setupTerrain's tickVisibleRenders
      this.tickVisibleRenders();
   }

   @Override
   public boolean ec$latchFlipped(long sectionKey) {
      return this.ec$flipped.contains(sectionKey);
   }

   @Override
   public int ec$latchFlippedCount() {
      return this.ec$flipped.size();
   }

   @Inject(method = "destroy", at = @At("HEAD"), remap = false)
   private void ec$destroy(CallbackInfo ci) {
      // builder is shutting down: an armed set is dropped, never waited on (shutdown cancels its queued jobs)
      this.ec$latchArmed = false;
      this.ec$latchCollector = null;
      ChunkBuildState.anyArmed = false;
      ChunkBuildLatch.clearCulled();
      this.ec$flipped.clear();
      this.ec$premeshQueue.clear();
      this.ec$premeshQueued.clear();
      this.ec$premeshInFlight.clear();
      this.ec$premeshDirty.clear();
      ChunkBuildState.premeshQueued = 0;
      ChunkBuildState.idleQueuedNow = 0;
      ServerBlockPromotion.clear();
   }

   // ===================================================================== 1b. server-block reserved lane

   @Inject(method = "submitSectionTasks", at = @At("HEAD"), remap = false)
   private void ec$submitServerBlockLane(
      ChunkJobCollector immediate, ChunkJobCollector oneFrame, ChunkJobCollector deferred, UploadResourceBudget uploadBudget, Viewport viewport, CallbackInfo ci
   ) {
      if (!ChunkBuildState.engineOn || !io.github.aeterna.Aeterna.immediateServerBlockUpdates) {
         return;
      }
      int cap = Math.max(1, io.github.aeterna.Tunables.serverBlockCapPerFrame);
      long[] buf = this.ec$serverBlockScratch;
      if (buf.length < cap) {
         buf = new long[cap];
         this.ec$serverBlockScratch = buf;
      }
      int count = ServerBlockPromotion.drain(buf, cap);
      if (count == 0) {
         return;
      }
      ChunkBuildState.routeServerBlock = true;
      try {
         for (int i = 0; i < count; i++) {
            RenderSection s = this.renderSections.getConsistent(buf[i]);
            if (s == null || s.isDisposed()) {
               ServerBlockPromotion.laneSkippedEmpty++;
               continue;
            }
            int pending = s.getPendingUpdate();
            if (pending == 0) {
               ServerBlockPromotion.laneSkippedEmpty++;
               continue;
            }
            this.submitSectionTask(deferred, s, pending & ~ChunkUpdateTypes.IMPORTANT, UnlimitedResourceBudget.INSTANCE, false);
            ServerBlockPromotion.laneSubmitted++;
            ServerBlockPromotion.laneStallsAvoided++;
         }
      } finally {
         ChunkBuildState.routeServerBlock = false;
      }
   }

   // ===================================================================== 2. pre-mesh

   @Unique
   private @Nullable IdleLaneAccess ec$lane() {
      return (Object)this.builder instanceof BuilderLaneAccess b ? b.ec$lane() : null;
   }

   @Unique
   private void ec$premesh(ChunkJobCollector collector, UploadResourceBudget uploadBudget) {
      boolean active = ChunkBuildState.premeshActive;
      IdleLaneAccess lane = this.ec$lane();
      if (active != this.ec$premeshWasActive) {
         this.ec$premeshWasActive = active;
         this.ec$premeshQueue.clear();
         this.ec$premeshQueued.clear();
         if (active) {
            this.ec$enqueueGrid();
         }
      }
      boolean idle = lane != null && ChunkBuildState.premeshIdleLane;
      boolean all = !idle || !active;
      long epoch = CullState.maskEpoch;
      // pre-mesh or the lane off: everything waiting becomes ordinary deferred work; otherwise jobs whose column Sodium draws
      // now, which only changes with the graph mask (jobs are queued for columns it culls)
      if (lane != null && lane.ec$idleQueued() > 0 && (all || epoch != this.ec$promotedEpoch)) {
         this.ec$promote(lane, all);
         ChunkBuildState.idleQueuedNow = lane.ec$idleQueued();
      }
      this.ec$promotedEpoch = epoch;
      if (!active) {
         ChunkBuildState.premeshQueued = 0;
         return;
      }
      int depth = Math.max(1, this.builder.getTotalThreadCount() * Math.max(1, io.github.aeterna.Tunables.premeshIdleDepthPerThread));
      while (!this.ec$premeshQueue.isEmpty()) {
         if (idle ? lane.ec$idleQueued() >= depth : !collector.hasBudgetRemaining()) {
            if (idle) {
               ChunkBuildState.premeshDepthStops++;
            } else {
               ChunkBuildState.premeshBudgetStops++;
            }
            break;
         }
         if (!uploadBudget.isAvailable()) {
            ChunkBuildState.premeshBudgetStops++;
            break;
         }
         long key = this.ec$premeshQueue.dequeueLong();
         this.ec$premeshQueued.remove(key);
         RenderSection section = this.renderSections.getConsistent(key);
         if (section == null || section.isDisposed() || section.getPendingUpdate() == 0) {
            ChunkBuildState.premeshAlreadyDone++;
            continue;
         }
         if (ChunkUpdateTypes.isImportant(section.getPendingUpdate())) {
            // Sodium's important lists own it
            ChunkBuildState.premeshSkippedImportant++;
            continue;
         }
         if (!CullState.cullsColumnQuiet(section.getChunkX(), section.getChunkZ())) {
            // a column Sodium draws: Sodium schedules it the frame its graph reaches it
            ChunkBuildState.premeshSkippedKept++;
            continue;
         }
         ChunkBuildState.routeIdle = idle;
         try {
            this.submitSectionTask(collector, section, uploadBudget);
         } finally {
            ChunkBuildState.routeIdle = false;
         }
         ChunkBuildState.premeshSubmitted++;
         this.ec$premeshInFlight.put(key, System.nanoTime());
      }
      ChunkBuildState.premeshQueued = this.ec$premeshQueue.size();
      ChunkBuildState.idleQueuedNow = lane != null ? lane.ec$idleQueued() : 0;
   }

   // Waiting idle jobs whose column Sodium draws now (door opened, mask removed) move to the back of Sodium's queue, where Sodium
   // would have put the section (its pending update went with the job). all = every waiting job.
   @Unique
   private void ec$promote(IdleLaneAccess lane, boolean all) {
      ArrayList<ChunkJob> jobs = this.ec$scratchJobs;
      jobs.clear();
      Iterator<ChunkJob> it = lane.ec$idleIterator();
      while (it.hasNext()) {
         jobs.add(it.next());
      }
      for (int i = 0, n = jobs.size(); i < n; i++) {
         ChunkJob job = jobs.get(i);
         RenderSection s = (RenderSection)((ChunkJobSignal)job).ec$section();
         if ((all || !CullState.cullsColumnQuiet(s.getChunkX(), s.getChunkZ())) && lane.ec$promote(job)) {
            ChunkBuildState.idlePromoted++;
         }
      }
      jobs.clear();
   }

   // Full pass over the grid once per activation (dungeon entered / renderer rebuilt); afterwards sections join the queue
   // through onSectionAdded / scheduleRebuild only.
   @Unique
   private void ec$enqueueGrid() {
      ChunkBuildState.premeshFullScans++;
      int pending = 0;
      int minY = this.level.getMinSectionY();
      int maxY = this.level.getMaxSectionY();
      for (int cx = ChunkBuildState.GRID_MIN; cx < ChunkBuildState.GRID_MIN + ChunkBuildState.GRID_SPAN; cx++) {
         for (int cz = ChunkBuildState.GRID_MIN; cz < ChunkBuildState.GRID_MIN + ChunkBuildState.GRID_SPAN; cz++) {
            for (int y = minY; y <= maxY; y++) {
               long key = SectionPos.asLong(cx, y, cz);
               RenderSection s = this.renderSections.getConsistent(key);
               if (s != null && s.getPendingUpdate() != 0) {
                  pending++;
                  this.ec$enqueue(key);
               }
            }
         }
      }
      ChunkBuildState.premeshPendingAtScan = pending;
   }

   @Unique
   private void ec$enqueue(long key) {
      if (this.ec$premeshQueued.add(key)) {
         this.ec$premeshQueue.enqueue(key);
         ChunkBuildState.premeshEnqueued++;
      }
   }

   @Inject(method = "onSectionAdded", at = @At("TAIL"), remap = false)
   private void ec$premeshAdded(int x, int y, int z, CallbackInfo ci) {
      if (this.ec$premeshWasActive && ChunkBuildState.inGrid(x, z)) {
         this.ec$enqueue(SectionPos.asLong(x, y, z));
      }
   }

   @Inject(method = "scheduleRebuild", at = @At("TAIL"), remap = false)
   private void ec$premeshRebuild(int x, int y, int z, boolean playerChanged, CallbackInfo ci) {
      if (this.ec$premeshInFlight.isEmpty() && !this.ec$premeshWasActive) {
         return;
      }
      long key = SectionPos.asLong(x, y, z);
      if (this.ec$premeshInFlight.containsKey(key)) {
         RenderSection s = this.renderSections.getConsistent(key);
         if (s != null && !s.isBuilt()) {
            // Sodium ignores block changes on sections that are not built yet: the in-flight pre-mesh snapshot would stay
            // stale. Rebuilt once its result is in (ec$onResult).
            this.ec$premeshDirty.add(key);
         }
      }
      if (this.ec$premeshWasActive && ChunkBuildState.inGrid(x, z)) {
         this.ec$enqueue(key);
      }
   }

   // Per build result: latch flips (entity recheck), pre-mesh latency, dirty-in-flight rebuild, and C1-4: a pre-mesh result in a
   // column the mask culls does not dirty Sodium's graph (the BFS never enters that column; any mask change forces a graph pass
   // in ChunkCullingFrameMixin).
   @ModifyReturnValue(method = "updateWithResult", at = @At("RETURN"), remap = false)
   private int ec$onResult(int changes, @Local(argsOnly = true) RenderSection section, @Local(ordinal = 1) int prevFlags) {
      if (this.ec$inLatch) {
         int newFlags = section.getRegion().getSectionFlags(section.getSectionIndex());
         if (ChunkBuildState.entityStateFlipped(prevFlags, newFlags, changes)) {
            this.ec$flipped.add(SectionPos.asLong(section.getChunkX(), section.getChunkY(), section.getChunkZ()));
         }
      }
      if (this.ec$premeshInFlight.isEmpty()) {
         return changes;
      }
      long key = SectionPos.asLong(section.getChunkX(), section.getChunkY(), section.getChunkZ());
      long at = this.ec$premeshInFlight.remove(key);
      if (at == 0L) {
         return changes;
      }
      long dt = System.nanoTime() - at;
      ChunkBuildState.premeshResults++;
      ChunkBuildState.premeshLatencyNanos += dt;
      if (dt > ChunkBuildState.premeshLatencyMaxNanos) {
         ChunkBuildState.premeshLatencyMaxNanos = dt;
      }
      if (this.ec$premeshDirty.remove(key)) {
         this.scheduleRebuild(section.getChunkX(), section.getChunkY(), section.getChunkZ(), false);
         ChunkBuildState.premeshDirtyRebuilds++;
      }
      if ((changes & 1) != 0 && CullState.cullsColumnQuiet(section.getChunkX(), section.getChunkZ())) {
         changes &= ~1;
         ChunkBuildState.premeshGraphDirtySkipped++;
         if (!this.ec$droppedDirtyPending) {
            this.ec$droppedDirtyPending = true;
            this.ec$droppedDirtyEpoch = CullState.maskEpoch;
         }
      }
      return changes;
   }

   // C1-4 owner: the graph-dirty bits dropped above are raised again here, before prepareRenderTrees decides on a graph pass, once
   // the mask has grown since the first drop (a dropped section's column may now be visible; growth is a superset, never late).
   // Before, this was only correct because ChunkCullingFrameMixin forces a graph pass on every mask change for its own reasons.
   @Inject(method = "prepareRenderTrees", at = @At("HEAD"), remap = false, require = 1)
   private void ec$raiseDroppedGraphDirty(Viewport viewport, FogParameters fog, boolean occlusion, CallbackInfo ci) {
      if (this.ec$droppedDirtyPending && CullState.growthEpoch > this.ec$droppedDirtyEpoch) {
         this.ec$droppedDirtyPending = false;
         this.needsGraphUpdate = true;
         ChunkBuildState.premeshGraphDirtyRaised++;
      }
   }

   // consumeCullTaskResults ends its read phase right after installing a pass's trees: that pass started with passStartEpoch
   // (one pass runs at a time, so the async thread's last start is this pass).
   @WrapWithCondition(
      method = "consumeCullTaskResults",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/storage/SectionStorage;endSafeReadPhase()V"
      ),
      remap = false,
      require = 1
   )
   private boolean ec$passConsumed(SectionStorage storage) {
      this.ec$consumedEpoch = ChunkBuildState.passStartEpoch;
      ChunkBuildState.passConsumeHooked = true;
      return true;
   }

   // ===================================================================== 3. graph skip

   @WrapWithCondition(
      method = "prepareRenderTrees",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSectionManager;scheduleAsyncWork(Lnet/caffeinemc/mods/sodium/client/render/viewport/Viewport;Lnet/caffeinemc/mods/sodium/client/util/FogParameters;Z)V"
      ),
      remap = false
   )
   private boolean ec$graphPass(RenderSectionManager self, Viewport viewport, FogParameters fog, boolean occlusion) {
      if (!ChunkBuildState.graphSkipActive()) {
         ChunkBuildState.graphPassesRun++;
         return true;
      }
      ChunkBuildState.graphPassesSkipped++;
      if (this.cameraChanged || this.needsGraphUpdate) {
         this.needsRenderListUpdate = true;
      }
      this.needsGraphUpdate = false;
      return false;
   }

   // Once a frame before the lists are finalized: reveal tracking, shadow compare of last frame's lists, and the choice of
   // Sodium's frustum walk (renderOutOfGraph) for this frame: graph-skip mode, or a stale graph after a reveal.
   @ModifyVariable(method = "finalizeRenderLists", at = @At("HEAD"), argsOnly = true, ordinal = 0, remap = false)
   private boolean ec$listSource(
      boolean updateChunksImmediately, @Local(argsOnly = true) Viewport viewport, @Local(argsOnly = true) FogParameters fog
   ) {
      if (!ChunkBuildState.engineOn) {
         return updateChunksImmediately;
      }
      boolean telemetry = ChunkBuildState.telemetry();
      if (telemetry || this.ec$shadowPendingFrame) {
         this.ec$countLists(telemetry);
      }
      if (telemetry) {
         this.ec$trackReveal();
      } else {
         this.ec$trackedGrowth = CullState.growthEpoch;
         this.ec$trackTiles = 0L;
      }
      if (ChunkBuildState.graphSkipShadow && this.ec$shadowLists != null) {
         this.ec$shadowCompare();
      }
      boolean listUpdate = this.needsRenderListUpdate || this.cameraChanged;
      if (ChunkBuildState.graphSkipShadow && CullState.viewMask != null && listUpdate) {
         this.ec$shadowViewport = viewport;
         this.ec$shadowFog = fog;
         this.ec$shadowMask = CullState.viewMask;
         this.ec$shadowLists = null; // set after the lists exist (next frame's HEAD reads this.renderLists)
         this.ec$shadowPendingFrame = true;
      }
      // the latch re-evaluates this frame's list decision with the same inputs
      this.ec$viewport = viewport;
      this.ec$fog = fog;
      this.ec$finalImmOriginal = updateChunksImmediately;
      return this.ec$effectiveImmediate(updateChunksImmediately, listUpdate, true);
   }

   // finalizeRenderLists' updateChunksImmediately as Chunk Build sees it: true = Sodium's frustum walk (renderOutOfGraph).
   @Unique
   private boolean ec$effectiveImmediate(boolean updateChunksImmediately, boolean listUpdate, boolean count) {
      if (updateChunksImmediately) {
         return true;
      }
      if (ChunkBuildState.graphSkipActive()) {
         if (listUpdate) {
            if (count) {
               ChunkBuildState.frustumWalks++;
            }
            return true;
         }
         return false;
      }
      long growth = CullState.growthEpoch;
      if (ChunkBuildState.staleFallbackArmed() && growth > this.ec$consumedEpoch) {
         if (growth != this.ec$kickedEpoch) {
            // one graph pass per reveal, whether or not anything else asks for one (culling switched off asks for none)
            this.ec$kickedEpoch = growth;
            this.needsGraphUpdate = true;
         }
         if (count) {
            ChunkBuildState.staleFallbackFrames++;
            ChunkBuildState.frustumWalks++;
         }
         return true;
      }
      return false;
   }

   @Unique private boolean ec$shadowPendingFrame;

   @Unique
   private void ec$countLists(boolean count) {
      SortedRenderLists lists = this.renderLists;
      if (lists == this.ec$countedLists) {
         return;
      }
      this.ec$countedLists = lists;
      if (count) {
         int n = 0;
         var lit = lists.iterator(false);
         while (lit.hasNext()) {
            n += lit.next().getSectionsWithGeometryCount();
         }
         if (ChunkBuildState.graphSkipActive()) {
            ChunkBuildState.lastListSectionsFrustum = n;
         } else {
            ChunkBuildState.lastListSectionsGraph = n;
         }
      }
      if (this.ec$shadowPendingFrame) {
         this.ec$shadowPendingFrame = false;
         this.ec$shadowLists = lists;
      }
   }

   @Unique
   private void ec$trackReveal() {
      long growth = CullState.growthEpoch;
      if (growth != this.ec$trackedGrowth) {
         this.ec$trackedGrowth = growth;
         this.ec$trackTiles = CullState.grownTiles;
         this.ec$trackFrames = 0;
         ChunkBuildState.reveals++;
      }
      long tiles = this.ec$trackTiles;
      if (tiles == 0L) {
         return;
      }
      if (tiles == CullState.GROWN_ALL) {
         // mask removed: every column is kept again; only the stale-graph fallback applies
         this.ec$trackTiles = 0L;
         return;
      }
      int unmeshed = 0;
      int stale = 0;
      int minY = this.level.getMinSectionY();
      int maxY = this.level.getMaxSectionY();
      long t = tiles;
      while (t != 0L) {
         int tile = Long.numberOfTrailingZeros(t);
         t &= t - 1L;
         for (int cx = ChunkBuildState.TILE_CX0[tile]; cx <= ChunkBuildState.TILE_CX1[tile]; cx++) {
            for (int cz = ChunkBuildState.TILE_CZ0[tile]; cz <= ChunkBuildState.TILE_CZ1[tile]; cz++) {
               for (int y = minY; y <= maxY; y++) {
                  RenderSection s = this.renderSections.getConsistent(SectionPos.asLong(cx, y, cz));
                  if (s == null || s.isDisposed()) {
                     continue;
                  }
                  if (!s.isBuilt()) {
                     if (s.getPendingUpdate() != 0 || ((com.engineerclient.culling.RenderSectionCoordAccess)(Object)s).ec$hasRunningJobs()) {
                        unmeshed++;
                     }
                  } else if (ChunkUpdateTypes.isRebuild(s.getPendingUpdate())) {
                     stale++;
                  }
               }
            }
         }
      }
      if (this.ec$trackFrames == 0) {
         ChunkBuildState.revealLastUnmeshed = unmeshed;
         if (unmeshed == 0) {
            ChunkBuildState.revealsClean++;
         }
      }
      this.ec$trackFrames++;
      if (stale > 0) {
         ChunkBuildState.revealFramesStaleMesh++;
      }
      if (unmeshed > 0) {
         ChunkBuildState.revealFramesUnmeshed++;
         ChunkBuildState.revealUnmeshedSections += unmeshed;
      } else if (stale == 0) {
         this.ec$trackTiles = 0L;
      }
   }

   // Graph-built lists of the previous frame vs what the frustum walk over built sections in kept columns would have listed
   // with the same viewport. Section keys with block geometry on both sides (the only ones a render list draws).
   @Unique
   private void ec$shadowCompare() {
      SortedRenderLists lists = this.ec$shadowLists;
      Viewport viewport = this.ec$shadowViewport;
      FogParameters fog = this.ec$shadowFog;
      CullMask mask = this.ec$shadowMask;
      this.ec$shadowLists = null;
      if (lists == null || viewport == null || fog == null || mask == null || lists != this.renderLists) {
         return;
      }
      LongOpenHashSet a = this.ec$shadowA;
      LongOpenHashSet b = this.ec$shadowB;
      a.clear();
      b.clear();
      var lit = lists.iterator(false);
      while (lit.hasNext()) {
         ChunkRenderList list = lit.next();
         RenderRegion region = list.getRegion();
         ByteIterator it = list.sectionsWithGeometryIterator(false);
         if (it == null) {
            continue;
         }
         while (it.hasNext()) {
            int idx = it.nextByteAsInt() & 0xFF;
            a.add(SectionPos.asLong(region.getChunkX() + ((idx >> 5) & 7), region.getChunkY() + (idx & 3), region.getChunkZ() + ((idx >> 2) & 7)));
         }
      }
      RenderRegionManager regs = this.regions;
      CoordinateSectionVisitor visitor = (x, y, z) -> {
         if (!mask.keeps(x, z)) {
            return;
         }
         RenderRegion region = regs.getForChunk(x, y, z);
         if (region != null && (region.getSectionFlags(LocalSectionIndex.pack(x, y, z)) & 1) != 0) {
            b.add(SectionPos.asLong(x, y, z));
         }
      };
      this.renderableSectionTree.prepareForTraversal();
      this.renderableSectionTree.traverse(visitor, viewport, this.getSearchDistance(fog), SodiumClientMod.options().performance.useSphericalRenderFog);
      int both = 0;
      int graphOnly = 0;
      var ia = a.iterator();
      while (ia.hasNext()) {
         if (b.contains(ia.nextLong())) {
            both++;
         } else {
            graphOnly++;
         }
      }
      int frustumOnly = b.size() - both;
      ChunkBuildState.shadowCompares++;
      ChunkBuildState.shadowBoth += both;
      ChunkBuildState.shadowGraphOnly += graphOnly;
      ChunkBuildState.shadowFrustumOnly += frustumOnly;
      ChunkBuildState.lastShadowGraphOnly = graphOnly;
      ChunkBuildState.lastShadowFrustumOnly = frustumOnly;
      ChunkBuildState.lastListSectionsFrustum = b.size();
   }
}
