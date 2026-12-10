package io.github.aeterna.prof;

import com.adm.utils.skyblock.LocationUtils;
import com.adm.utils.skyblock.dungeon.DungeonUtils;
import com.engineerclient.p3sim.P3Sim;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.device.DeviceInfo;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FrameWatch;
import io.github.aeterna.NameTagReplay;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.SubmitReplay;
import io.github.aeterna.TextLayoutCache;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.gpu.GpuRegionBatchManager;
import io.github.aeterna.gpu.GpuRetainedPool;
import io.github.aeterna.gpu.HologramGpuBatchManager;
import io.github.aeterna.gpu.ItemGpuBatchManager;
import io.github.aeterna.gpu.RigidGpuBatchManager;
import io.github.aeterna.gui.GuiItemCache;
import io.github.aeterna.gui.GuiTextCache;
import io.github.aeterna.gui.RetainedHudCache;
import java.io.BufferedWriter;
import java.io.IOException;
import java.lang.management.BufferPoolMXBean;
import java.lang.management.GarbageCollectorMXBean;
import java.lang.management.ManagementFactory;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.fabricmc.fabric.api.client.command.v2.FabricClientCommandSource;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Util;
import org.jspecify.annotations.Nullable;

/**
 * Unified GPU + CPU profiler backing /aeterna prof.
 * - Zero overhead when inactive (single static boolean branch).
 * - Zero polling aliasing: records 100% of frames directly on the Render thread.
 * - Uses standard RenderPearl GpuQueryPool timestamps (works with or without Polydium/Sodium).
 * - Writes AI-friendly .summary.json and 1-second .windows.jsonl asynchronously on Util.ioPool().
 */
public final class AeternaProfiler {
   public static volatile boolean active = false;

   private static final ProfCounters COUNTERS = new ProfCounters();
   private static final GpuTimestampRing GPU_RING = new GpuTimestampRing();
   private static final FrameRecordRing RING = new FrameRecordRing();
   private static final long[] SCRATCH_GPU_BUCKETS = new long[ProfPassBucket.COUNT];
   private static final ProfPhases PHASES = new ProfPhases();
   private static final long[] WINDOW_PHASE_NS = new long[ProfPhases.COUNT];
   private static int phaseHooksSeen;
   private static String jfrStatus = "{\"available\": false, \"reason\": \"not started\"}";
   private static final long[] START_WARM_POOL = new long[7];
   // Per packet type (render thread): long[3] = { count, totalNs, maxNs }
   private static final IdentityHashMap<Class<?>, long[]> PACKET_TIMINGS = new IdentityHashMap<>(128);
   private static final long[] START_COALESCER = new long[4];
   private static final long[] START_VIS = new long[5];

   // Exact Render-thread allocation tracking via com.sun.management.ThreadMXBean (zero alloc)
   private static final com.sun.management.@Nullable ThreadMXBean SUN_THREAD_MX = resolveSunThreadMx();
   private static final List<GarbageCollectorMXBean> GC_BEANS = ManagementFactory.getGarbageCollectorMXBeans();
   private static final List<BufferPoolMXBean> BUFFER_POOLS = ManagementFactory.getPlatformMXBeans(BufferPoolMXBean.class);

   // Per-module timing table (Render thread only): long[6] = { tickNs, tickMaxNs, renderNs, renderMaxNs, eventNs, eventMaxNs }
   private static final IdentityHashMap<Class<?>, long[]> MODULE_TIMINGS = new IdentityHashMap<>(128);
   public static final int MODULE_BUCKET_TICK = 0;
   public static final int MODULE_BUCKET_RENDER = 1;
   public static final int MODULE_BUCKET_EVENT = 2;
   // Per-HUD-widget rebuild count (Render thread only)
   private static final java.util.HashMap<String, long[]> HUD_WIDGET_CHANGES = new java.util.HashMap<>(64);
   // Per-HUD-layer rebuild count (Render thread only, bits 0..5 matching FrameWatch.HUD_MASK_*)
   private static final long[] HUD_LAYER_REBUILDS = new long[6];
   // Per-VMA-label create stats (Render thread only): long[2] = { count, bytes }
   private static final java.util.HashMap<String, long[]> VMA_LABELS = new java.util.HashMap<>(64);
   private static boolean screenOpen;
   // HUD widget names / VMA labels not recorded because Tunables.profNameCap was reached (session).
   private static long droppedNames;

   private static long sessionStartNs;
   private static long sessionEndTargetNs;
   private static long renderThreadId = -1L;
   private static long frameIndex;
   private static long prevFrameStartNs;
   private static long prevAllocBytes;
   private static long totalAllocBytes;
   private static long heapStartMb;
   private static long heapPeakMb;
   private static long startGcCount;
   private static long prevGcCount;
   private static long startGcMs;

   // 1-second window tracking
   private static long windowStartNs;
   private static long windowFrames;
   private static long windowAllocStartBytes;
   private static long windowGcStartMs;
   private static long windowVmaCreates;
   private static long windowDraws;
   private static long windowGpuNs;
   private static long windowGpuFrames;
   // per-window driver time: a presentation-path change (e.g. after alt-tab) shows as a step here
   private static long windowWaitNs;
   private static long windowSubmitNs;
   private static final List<String> WINDOW_LINES = new ArrayList<>(320);
   // DriverStats snapshots: session start, window start, frame start (per-frame submit/sem-wait counts for worst frames)
   private static final long[] DRV_SESSION = new long[DriverStats.COUNT];
   private static final long[] DRV_WINDOW = new long[DriverStats.COUNT];
   private static final long[] DRV_NOW = new long[DriverStats.COUNT];
   private static long drvFrameSubmits0;
   private static long drvFrameSemWaits0;

   // Cached context strings (updated once per tick, zero per-frame String alloc)
   private static String cachedContextKey = "none|Unknown";
   private static String cachedFullContext = "none|-1|Unknown";
   private static @Nullable String lastScreenName;
   private static int lastPlayers = Integer.MIN_VALUE;
   private static int lastAreaHash;

   // Cache snapshots at session start for exact deltas
   private static long startHudRebuilds, startHudReuses;
   private static long startVertexHits, startVertexMisses;
   private static long startRigidUploads, startRigidHits, startRigidDraws;
   private static long startCellUploads, startCellDraws;
   private static long startItemUploads, startItemHits;
   private static long startHoloUploads, startHoloDraws;
   private static long startStateHits, startStateRebuilt;
   private static long[] startLiveState = io.github.aeterna.LiveStateStats.snapshot();
   private static long startLayoutHits, startLayoutMisses;
   private static long startNameTagHits, startNameTagMisses;
   private static long startSubmitHits, startSubmitMisses;
   private static long startGuiItemHits, startGuiItemMisses;
   private static long startGuiTextHits, startGuiTextMisses;
   private static long startEntitiesSkipped, startCellsCulled, startHologramsSkipped;
   private static long startPoolHits, startPoolMisses;

   // Tick wave section (event bus gates, entity index, ADR dirty diff, chat dispatch) + session-start reset hook; set by TickEngine.
   public static volatile java.util.function.@Nullable Supplier<String> tickWaveJson;
   public static volatile @Nullable Runnable tickWaveStart;
   // Hook wave section (per-frame/per-entity hook costs: particle cull, entity hide, event posting, nametag LOS, POV pools,
   // zoom/sound/HUD clamp) + session-start reset hook; set by HookEngine.
   public static volatile java.util.function.@Nullable Supplier<String> hookWaveJson;
   public static volatile @Nullable Runnable hookWaveStart;
   // Retained world overlays section + session-start snapshot hook; set by WorldOverlays.
   public static volatile java.util.function.@Nullable Supplier<String> worldOverlaysJson;
   public static volatile @Nullable Runnable worldOverlaysStart;
   // Per-second world overlay numbers for the windows.jsonl lines ("wo"): deltas since the previous window; set by WorldOverlays.
   public static volatile java.util.function.@Nullable Supplier<String> worldOverlaysWindowJson;
   // Terrain draw path (multi-draw-indirect vs Sodium per-region, project K) section, session-start hook and per-window field
   // ("terrainDraw" in windows.jsonl); set by TerrainDraw.
   public static volatile java.util.function.@Nullable Supplier<String> terrainDrawJson;
   public static volatile @Nullable Runnable terrainDrawStart;
   public static volatile java.util.function.@Nullable Supplier<String> terrainDrawWindow;
   // Chunk build section (refresh-deadline waits, dungeon pre-mesh, reveal tracking, graph skip, doorway links, renderer
   // buffer pools, HUD tile blits) + session-start hook + per-window fragment for windows.jsonl; set by ChunkBuildEngine.
   public static volatile java.util.function.@Nullable Supplier<String> chunkBuildJson;
   public static volatile @Nullable Runnable chunkBuildStart;
   public static volatile java.util.function.@Nullable Supplier<String> chunkBuildWindowJson;
   // Item & name-tag engine section + session-start snapshot hook + per-window object; set by ItemNameTagEngine.
   public static volatile java.util.function.@Nullable Supplier<String> nameTagsItemsJson;
   public static volatile @Nullable Runnable nameTagsItemsStart;
   public static volatile java.util.function.@Nullable Supplier<String> nameTagsItemsWindow;
   // Entity engine (project J: instanced entity models + pose-only live refresh) section + start hook + per-window object; set by EntityEngine.
   public static volatile java.util.function.@Nullable Supplier<String> entityInstancingJson;
   public static volatile @Nullable Runnable entityInstancingStart;
   public static volatile java.util.function.@Nullable Supplier<String> entityInstancingWindow;

   private static @Nullable String lastOutputSummaryName;
   private static @Nullable String lastChatSummary;

   private AeternaProfiler() {
   }

   private static com.sun.management.@Nullable ThreadMXBean resolveSunThreadMx() {
      try {
         var mx = ManagementFactory.getThreadMXBean();
         if (mx instanceof com.sun.management.ThreadMXBean sun && sun.isThreadAllocatedMemorySupported()) {
            if (!sun.isThreadAllocatedMemoryEnabled()) {
               sun.setThreadAllocatedMemoryEnabled(true);
            }
            return sun;
         }
      } catch (Throwable ignored) {
      }
      return null;
   }

   private static long currentThreadAllocBytes() {
      if (SUN_THREAD_MX == null || renderThreadId < 0L) {
         return 0L;
      }
      long b = SUN_THREAD_MX.getThreadAllocatedBytes(renderThreadId);
      return Math.max(0L, b);
   }

   private static long totalGcCount() {
      long c = 0L;
      for (int i = 0, n = GC_BEANS.size(); i < n; i++) {
         long v = GC_BEANS.get(i).getCollectionCount();
         if (v > 0L) c += v;
      }
      return c;
   }

   private static long totalGcMs() {
      long t = 0L;
      for (int i = 0, n = GC_BEANS.size(); i < n; i++) {
         long v = GC_BEANS.get(i).getCollectionTime();
         if (v > 0L) t += v;
      }
      return t;
   }

   private static long usedHeapMb() {
      Runtime rt = Runtime.getRuntime();
      return (rt.totalMemory() - rt.freeMemory()) >> 20;
   }

   private static long directMemMb() {
      for (int i = 0, n = BUFFER_POOLS.size(); i < n; i++) {
         BufferPoolMXBean p = BUFFER_POOLS.get(i);
         if ("direct".equals(p.getName())) {
            return Math.max(0L, p.getMemoryUsed()) >> 20;
         }
      }
      return 0L;
   }

   public static int start(FabricClientCommandSource source, int seconds) {
      if (active) {
         source.sendError(Component.literal("[Aeterna] Profiler is already running. Use /aeterna prof stop."));
         return 0;
      }
      int clampedSec = seconds <= 0 ? 0 : Math.min(300, seconds);
      RING.reset();
      COUNTERS.resetFrame();
      MODULE_TIMINGS.clear();
      SESSION_EPOCH++;
      HUD_WIDGET_CHANGES.clear();
      VMA_LABELS.clear();
      WINDOW_LINES.clear();
      droppedNames = 0L;

      boolean gpuOk = GPU_RING.init();
      long now = System.nanoTime();
      sessionStartNs = now;
      sessionEndTargetNs = clampedSec > 0 ? now + clampedSec * 1_000_000_000L : 0L;
      renderThreadId = Thread.currentThread().threadId();
      frameIndex = 0L;
      prevFrameStartNs = 0L;
      prevAllocBytes = currentThreadAllocBytes();
      totalAllocBytes = 0L;
      heapStartMb = usedHeapMb();
      heapPeakMb = heapStartMb;
      startGcCount = totalGcCount();
      prevGcCount = startGcCount;
      startGcMs = totalGcMs();

      windowStartNs = now;
      windowFrames = 0L;
      windowAllocStartBytes = prevAllocBytes;
      windowGcStartMs = startGcMs;
      windowVmaCreates = 0L;
      windowDraws = 0L;
      windowGpuNs = 0L;
      windowGpuFrames = 0L;

      snapshotStartCaches();
      DriverStats.snapshot(DRV_SESSION);
      DriverStats.snapshot(DRV_WINDOW);
      drvFrameSubmits0 = DriverStats.T[DriverStats.QUEUE_SUBMITS];
      drvFrameSemWaits0 = DriverStats.T[DriverStats.SEM_WAIT_CALLS];
      PHASES.reset();
      Arrays.fill(WINDOW_PHASE_NS, 0L);
      phaseHooksSeen = 0;
      ProfEvents.reset();
      PACKET_TIMINGS.clear();
      START_VIS[0] = SpatialVisibilityCache.filterFrames;
      START_VIS[1] = SpatialVisibilityCache.filterInput;
      START_VIS[2] = SpatialVisibilityCache.filterSurvivors;
      io.github.aeterna.culling.VisWave.profStart();
      START_COALESCER[0] = io.github.aeterna.LevelSwapCoalescer.deferred;
      START_COALESCER[1] = io.github.aeterna.LevelSwapCoalescer.applied;
      START_COALESCER[2] = io.github.aeterna.LevelSwapCoalescer.skippedIntermediate;
      START_COALESCER[3] = io.github.aeterna.LevelSwapCoalescer.dirtyDropped;
      snapshotWarmPool(START_WARM_POOL);
      updateTickContext(Minecraft.getInstance());
      Runnable twStart = tickWaveStart;
      if (twStart != null) {
         try { twStart.run(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] tickWave start hook failed: {}", t.toString()); }
      }
      Runnable hwStart = hookWaveStart;
      if (hwStart != null) {
         try { hwStart.run(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] hookWave start hook failed: {}", t.toString()); }
      }
      Runnable cbStart = chunkBuildStart;
      if (cbStart != null) {
         try { cbStart.run(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] chunkBuild start hook failed: {}", t.toString()); }
      }
      Runnable woStart = worldOverlaysStart;
      if (woStart != null) {
         try { woStart.run(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] worldOverlays start hook failed: {}", t.toString()); }
      }
      Runnable tdStart = terrainDrawStart;
      if (tdStart != null) {
         try { tdStart.run(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] terrainDraw start hook failed: {}", t.toString()); }
      }
      Runnable ntiStart = nameTagsItemsStart;
      if (ntiStart != null) {
         try { ntiStart.run(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] nameTagsItems start hook failed: {}", t.toString()); }
      }
      Runnable eiStart = entityInstancingStart;
      if (eiStart != null) {
         try { eiStart.run(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] entityInstancing start hook failed: {}", t.toString()); }
      }
      active = true;
      ProfJfr.start();
      jfrStatus = "{\"available\": true, \"state\": \"recording\"}";
      event("sessionStart", renderDistanceDetail() + " " + windowDetail() + " " + engineConfigDetail(), false);

      String durStr = clampedSec > 0 ? clampedSec + "s" : "manual";
      source.sendFeedback(Component.literal(
         "[Aeterna] Profiler started (" + durStr + ", gpuTimestamps=" + gpuOk + ")"
      ));
      return 1;
   }

   public static int stop(@Nullable FabricClientCommandSource source) {
      if (!active) {
         if (source != null) {
            source.sendError(Component.literal("[Aeterna] Profiler is not running."));
         }
         return 0;
      }
      finishSession(source);
      return 1;
   }

   public static int status(FabricClientCommandSource source) {
      if (!active) {
         String msg = lastChatSummary != null
            ? "[Aeterna] Profiler idle. Last run: " + lastChatSummary
            : "[Aeterna] Profiler idle. Run /aeterna prof start [seconds].";
         source.sendFeedback(Component.literal(msg));
         return 1;
      }
      double elapsed = (System.nanoTime() - sessionStartNs) / 1_000_000_000.0;
      source.sendFeedback(Component.literal(String.format(
         Locale.ROOT,
         "[Aeterna] Profiler running %.1fs | frames=%d avg=%.2fms p99=%.2fms | gpuHarvested=%d dropped=%d",
         elapsed, RING.totalFrames(), RING.avgMs(), RING.percentileMs(99.0),
         GPU_RING.harvestedFrames(), GPU_RING.droppedFrames()
      )));
      return 1;
   }

   public static int dump(FabricClientCommandSource source) {
      if (active) {
         writeFiles(source, false);
         return 1;
      }
      if (lastChatSummary != null) {
         source.sendFeedback(Component.literal("[Aeterna] Last profile: " + lastChatSummary + " (" + lastOutputSummaryName + ")"));
         return 1;
      }
      source.sendError(Component.literal("[Aeterna] No profile data yet. Run /aeterna prof start [seconds]."));
      return 0;
   }

   public static void onDisconnect() {
      if (active) {
         finishSession(null);
      }
   }

   public static void onDeviceClose() {
      active = false;
      GPU_RING.close();
   }

   // --- Phase timers / events (render thread only; the netty half of packet handlers is ignored) ---

   static boolean onRenderThread() {
      return Thread.currentThread().threadId() == renderThreadId;
   }

   private static long currentAlloc() {
      return SUN_THREAD_MX == null ? 0L : SUN_THREAD_MX.getCurrentThreadAllocatedBytes();
   }

   public static void phaseBegin(int phase) {
      if (active && onRenderThread()) {
         PHASES.begin(phase, currentAlloc());
      }
   }

   public static void phaseEnd(int phase) {
      if (active && onRenderThread()) {
         PHASES.end(phase, currentAlloc());
         phaseHooksSeen |= 1 << phase;
      }
   }

   public static void event(String type, String detail, boolean withStack) {
      if (active && onRenderThread()) {
         ProfEvents.record(type, detail, withStack);
      }
   }

   public static void recordPacket(Class<?> type, long ns) {
      if (!active || !onRenderThread()) {
         return;
      }
      long[] slot = PACKET_TIMINGS.get(type);
      if (slot == null) {
         if (PACKET_TIMINGS.size() >= 256) {
            return;
         }
         slot = new long[3];
         PACKET_TIMINGS.put(type, slot);
      }
      slot[0]++;
      slot[1] += ns;
      if (ns > slot[2]) {
         slot[2] = ns;
      }
      COUNTERS.packetsHandled++;
      if (ns > COUNTERS.slowPacketNs) {
         COUNTERS.slowPacketNs = ns;
         COUNTERS.slowPacketClass = type;
      }
   }

   public static long currentFrameIndex() {
      return frameIndex;
   }

   public static double sessionMs() {
      return (System.nanoTime() - sessionStartNs) / 1_000_000.0;
   }

   public static String renderDistanceDetail() {
      try {
         Minecraft mc = Minecraft.getInstance();
         return "renderDistance=" + mc.options.renderDistance().get() + " effective=" + mc.options.getEffectiveRenderDistance()
            + " level=" + (mc.level == null ? "null" : mc.level.dimension() + "@" + Integer.toHexString(System.identityHashCode(mc.level)));
      } catch (Throwable t) {
         return "renderDistance=?";
      }
   }

   public static String windowDetail() {
      try {
         Minecraft mc = Minecraft.getInstance();
         return "window=" + mc.getWindow().getWidth() + "x" + mc.getWindow().getHeight() + " vsync=" + mc.options.enableVsync().get()
            + " fpsLimit=" + mc.options.framerateLimit().get() + " focused=" + mc.isWindowActive();
      } catch (Throwable t) {
         return "window=?";
      }
   }

   private static String engineConfigDetail() {
      return "aeterna=" + Aeterna.enabled + " retainedHud=" + Aeterna.retainedHud + " reuseEntityStates=" + Aeterna.reuseEntityStates
         + " appearanceCache=" + Aeterna.entityAppearanceCache + " recheckTicks=" + Aeterna.entityStateRecheckTicks
         + " gpuRetained=" + Aeterna.gpuRetained + " spatialCulling=" + Aeterna.spatialCulling;
   }

   private static void snapshotWarmPool(long[] out) {
      out[0] = io.github.aeterna.gpu.StagedBufferWarmPool.ttlEvictions;
      out[1] = io.github.aeterna.gpu.StagedBufferWarmPool.ttlEvictedBytes;
      out[2] = io.github.aeterna.gpu.StagedBufferWarmPool.capacityEvictions;
      out[3] = io.github.aeterna.gpu.StagedBufferWarmPool.capacityEvictedBytes;
      out[4] = io.github.aeterna.gpu.StagedBufferWarmPool.oversizeRejects;
      out[5] = io.github.aeterna.gpu.StagedBufferWarmPool.warmHits;
      out[6] = io.github.aeterna.gpu.StagedBufferWarmPool.warmMisses;
   }

   // --- Render-thread lifecycle hooks ---

   public static void onFrameStart() {
      if (!active) {
         return;
      }
      long now = System.nanoTime();
      if (prevFrameStartNs != 0L) {
         long durationNs = now - prevFrameStartNs;
         long allocNow = currentThreadAllocBytes();
         long frameAlloc = Math.max(0L, allocNow - prevAllocBytes);
         prevAllocBytes = allocNow;
         totalAllocBytes += frameAlloc;
         long gcNow = totalGcCount();
         int frameGc = (int)Math.max(0L, gcNow - prevGcCount);
         prevGcCount = gcNow;

         long drvSubmits = DriverStats.T[DriverStats.QUEUE_SUBMITS];
         long drvSemWaits = DriverStats.T[DriverStats.SEM_WAIT_CALLS];
         COUNTERS.vkQueueSubmits = (int)(drvSubmits - drvFrameSubmits0);
         COUNTERS.vkSemWaits = (int)(drvSemWaits - drvFrameSemWaits0);
         drvFrameSubmits0 = drvSubmits;
         drvFrameSemWaits0 = drvSemWaits;
         RING.recordFrame(frameIndex, durationNs, COUNTERS, PHASES, frameAlloc, frameGc, cachedContextKey, cachedFullContext);
         for (int i = 0; i < ProfPhases.COUNT; i++) {
            WINDOW_PHASE_NS[i] += PHASES.frameNs[i];
         }
         PHASES.endFrame();
         windowFrames++;
         windowVmaCreates += COUNTERS.vmaBufferCreates;
         windowWaitNs += COUNTERS.vkWaitSemaphoresNs;
         windowSubmitNs += COUNTERS.vkQueueSubmitNs;
         windowDraws += COUNTERS.totalDraws();

         if (now - windowStartNs >= 1_000_000_000L) {
            flushWindowLine(now, allocNow);
         }

         if (sessionEndTargetNs > 0L && now >= sessionEndTargetNs) {
            finishSession(null);
            return;
         }
      }

      prevFrameStartNs = now;
      frameIndex++;
      COUNTERS.resetFrame();
      GPU_RING.beginFrame(frameIndex);
   }

   public static void onSubmit() {
      if (!active) {
         return;
      }
      Arrays.fill(SCRATCH_GPU_BUCKETS, 0L);
      long gpuTotal = GPU_RING.rotateAndHarvest(SCRATCH_GPU_BUCKETS);
      if (gpuTotal >= 0L) {
         GPU_RING.noteHarvestResult(gpuTotal);
         RING.recordGpuHarvest(gpuTotal, SCRATCH_GPU_BUCKETS, cachedContextKey);
         windowGpuNs += gpuTotal;
         windowGpuFrames++;
      }
   }

   public static void updateTickContext(Minecraft mc) {
      if (!active) {
         return;
      }
      try {
         Screen open = mc.gui.screen();
         screenOpen = open != null;
         String screen = open == null ? "none" : open.getClass().getSimpleName();
         int players = mc.level == null ? -1 : mc.level.players().size();
         String phase;
         if (P3Sim.INSTANCE.getInSim()) {
            phase = "P3Sim";
         } else if (DungeonUtils.INSTANCE.getInBoss()) {
            phase = "DungeonBoss";
         } else if (DungeonUtils.INSTANCE.getInClear()) {
            phase = "DungeonClear";
         } else {
            phase = LocationUtils.INSTANCE.getCurrentArea().name();
         }
         int areaHash = phase.hashCode();
         if (lastScreenName != null && !screen.equals(lastScreenName)) {
            event("screen", lastScreenName + " -> " + screen, false);
         }
         if (lastAreaHash != 0 && areaHash != lastAreaHash) {
            event("area", phase, false);
         }
         if (players != lastPlayers || !screen.equals(lastScreenName) || areaHash != lastAreaHash) {
            lastScreenName = screen;
            lastPlayers = players;
            lastAreaHash = areaHash;
            cachedContextKey = screen + "|" + phase;
            cachedFullContext = screen + "|" + players + "|" + phase;
         }
      } catch (RuntimeException ignored) {
      }
   }

   // --- Exclusive CPU phase recorders ---

   public static void recordTickNs(long ns) {
      if (active) COUNTERS.tickNs += ns;
   }

   public static void recordPollEventsNs(long ns) {
      if (active) COUNTERS.pollEventsNs += ns;
   }

   public static void recordExtractTotalNs(long totalNs) {
      if (active) {
         // extract = world + GUI; GUI (Gui.extractRenderState phase) contains the HUD layer captures. All three exclusive.
         long gui = PHASES.frameNs[ProfPhases.EXTRACT_GUI];
         if (gui > 0L) {
            COUNTERS.extractWorldNs += Math.max(0L, totalNs - gui);
            COUNTERS.extractGuiNs += Math.max(0L, gui - COUNTERS.hudCaptureNs);
         } else {
            COUNTERS.extractWorldNs += Math.max(0L, totalNs - COUNTERS.hudCaptureNs);
         }
      }
   }

   public static void recordHudCaptureNs(long ns) {
      if (active) COUNTERS.hudCaptureNs += ns;
   }

   public static void recordHudRebuild(int maskBit) {
      if (active) {
         COUNTERS.hudRebuiltMask |= maskBit;
         int idx = Integer.numberOfTrailingZeros(maskBit);
         if (idx >= 0 && idx < HUD_LAYER_REBUILDS.length) {
            HUD_LAYER_REBUILDS[idx]++;
         }
      }
   }

   public static void recordWorldSubmitNs(long ns) {
      if (active) COUNTERS.worldSubmitNs += ns;
   }

   public static void recordGuiRenderNs(long ns) {
      if (active) COUNTERS.guiRenderNs += ns;
   }

   public static void recordPresentWaitNs(long ns) {
      if (active) {
         COUNTERS.presentWaitNs += ns;
         COUNTERS.vkWaitSemaphoresNs += ns;
      }
   }

   public static void recordAcquireNs(long ns) {
      if (active) COUNTERS.vkAcquireNextImageNs += ns;
   }

   public static void recordBlitNs(long ns) {
      if (active) COUNTERS.presentBlitNs += ns;
   }

   public static void recordPresentSubmitNs(long ns) {
      if (active) {
         COUNTERS.presentSubmitNs += ns;
         COUNTERS.vkQueuePresentNs += ns;
      }
   }

   public static boolean isScreenOpen() {
      return screenOpen;
   }

   public static void recordHudWidgetChange(String name) {
      if (!active || name == null) return;
      long[] c = HUD_WIDGET_CHANGES.get(name);
      if (c == null) {
         if (HUD_WIDGET_CHANGES.size() >= io.github.aeterna.Tunables.profNameCap) {
            droppedNames++;
            return;
         }
         c = new long[1];
         HUD_WIDGET_CHANGES.put(name, c);
      }
      c[0]++;
   }

   public static void recordQueueSubmitNs(long ns) {
      if (active) {
         COUNTERS.vkQueueSubmitNs += ns;
         COUNTERS.presentSubmitNs += ns;
      }
   }

   public static void recordVmaCreate(long ns, long bytes) {
      recordVmaCreate(ns, bytes, null);
   }

   public static void recordVmaCreate(long ns, long bytes, @Nullable String label) {
      if (active) {
         COUNTERS.vmaBufferCreates++;
         COUNTERS.vmaBufferCreateNs += ns;
         COUNTERS.vmaBufferBytes += bytes;
         if (COUNTERS.vmaLabelCount < ProfCounters.MAX_FRAME_VMA) {
            COUNTERS.vmaLabels[COUNTERS.vmaLabelCount] = label == null ? "?" : label;
            COUNTERS.vmaLabelBytes[COUNTERS.vmaLabelCount] = bytes;
            COUNTERS.vmaLabelCount++;
         }
         if (label != null) {
            String key = normalizeVmaLabel(label);
            long[] slot = VMA_LABELS.get(key);
            if (slot == null) {
               if (VMA_LABELS.size() >= io.github.aeterna.Tunables.profNameCap) {
                  droppedNames++;
                  return;
               }
               slot = new long[2];
               VMA_LABELS.put(key, slot);
            }
            slot[0]++;
            slot[1] += bytes;
         }
      }
   }

   private static String normalizeVmaLabel(String label) {
      if (label.startsWith("Aeterna Cell ")) return "Aeterna Cell";
      if (label.startsWith("Aeterna RigidMesh ")) return "Aeterna RigidMesh";
      return label;
   }

   public static void recordStagingUpload(long bytes) {
      if (active) {
         COUNTERS.stagingUploads++;
         COUNTERS.stagingUploadBytes += bytes;
      }
   }

   // --- RenderPass & CommandEncoder hooks ---

   public static void onRenderPassBegin(RenderPass pass, @Nullable String label) {
      if (!active) {
         return;
      }
      int bucket = ProfPassBucket.classify(label);
      COUNTERS.activeBucket = bucket;
      COUNTERS.activePassStartNs = System.nanoTime();
      COUNTERS.renderPassOpens[bucket]++;
      GPU_RING.beginPass(pass, bucket);
   }

   public static void onRenderPassEnd(RenderPass pass) {
      if (!active) {
         return;
      }
      int b = COUNTERS.activeBucket;
      if (COUNTERS.activePassStartNs != 0L && b >= 0 && b < ProfPassBucket.COUNT) {
         COUNTERS.cpuPassSubmitNs[b] += System.nanoTime() - COUNTERS.activePassStartNs;
      }
      COUNTERS.activePassStartNs = 0L;
      GPU_RING.endPass(pass);
   }

   public static void onBlitBegin(CommandEncoder encoder) {
      if (active) GPU_RING.writeEncoderPairStart(encoder, ProfPassBucket.SWAPCHAIN_BLIT);
   }

   public static void onBlitEnd(CommandEncoder encoder) {
      if (active) GPU_RING.writeEncoderPairEnd(encoder);
   }

   public static void onSetPipeline() {
      if (active) COUNTERS.pipelineBinds[COUNTERS.activeBucket]++;
   }

   public static void onSetUniform(boolean isTexture) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      if (isTexture) COUNTERS.textureBinds[b]++;
      else COUNTERS.uniformWrites[b]++;
   }

   public static void onScissorChange() {
      if (active) COUNTERS.scissorChanges[COUNTERS.activeBucket]++;
   }

   public static void onDraw(int vertexCount, int instanceCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b]++;
      if (instanceCount > 1) COUNTERS.instancedDraws[b]++;
      COUNTERS.vertices[b] += (long)vertexCount * Math.max(1, instanceCount);
   }

   public static void onDrawIndexed(int indexCount, int instanceCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b]++;
      if (instanceCount > 1) COUNTERS.instancedDraws[b]++;
      COUNTERS.indices[b] += (long)indexCount * Math.max(1, instanceCount);
   }

   public static void onMultiDraw(int drawCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b] += Math.max(1, drawCount);
      COUNTERS.multiDraws[b]++;
   }

   public static void onIndirectDraw(int drawCount) {
      if (!active) return;
      int b = COUNTERS.activeBucket;
      COUNTERS.drawCalls[b] += Math.max(1, drawCount);
      COUNTERS.indirectDraws[b]++;
   }

   /**
    * Optional zero-alloc per-listener module timing hook (Render thread only).
    */
   public static void recordModuleNs(Class<?> owner, long ns, boolean isTick) {
      recordModuleNs(owner, ns, isTick ? MODULE_BUCKET_TICK : MODULE_BUCKET_RENDER);
   }

   /**
    * Zero-alloc per-listener module timing hook split by bucket (tick / renderExtract / other events).
    */
   public static void recordModuleNs(Class<?> owner, long ns, int bucket) {
      if (!active || owner == null) {
         return;
      }
      addModuleNs(moduleSlot(owner), ns, bucket);
   }

   /**
    * Tick handler timing: module totals plus the frame's slowest handler (worstFrames slowTick). Render thread only.
    */
   public static void recordTickNs(Class<?> owner, long ns) {
      if (!active) {
         return;
      }
      addModuleNs(moduleSlot(owner), ns, MODULE_BUCKET_TICK);
      noteTickNs(owner, ns);
   }

   public static void noteTickNs(Class<?> owner, long ns) {
      COUNTERS.tickHandlersNs += ns;
      if (ns > COUNTERS.slowTickNs) {
         COUNTERS.slowTickNs = ns;
         COUNTERS.slowTickClass = owner;
      }
   }

   // Keys are subscriber classes (finite, code-defined set) -> no cap. The event bus caches the slot on its listener per session.
   private static int SESSION_EPOCH;

   public static int sessionEpoch() {
      return SESSION_EPOCH;
   }

   public static long[] moduleSlot(Class<?> owner) {
      long[] slot = MODULE_TIMINGS.get(owner);
      if (slot == null) {
         slot = new long[6];
         MODULE_TIMINGS.put(owner, slot);
      }
      return slot;
   }

   public static void addModuleNs(long[] slot, long ns, int bucket) {
      if (!active) {
         return;
      }
      int idx = switch (bucket) {
         case MODULE_BUCKET_TICK -> 0;
         case MODULE_BUCKET_RENDER -> 2;
         default -> 4;
      };
      slot[idx] += ns;
      if (ns > slot[idx + 1]) slot[idx + 1] = ns;
   }

   // --- Window & Session Finalization ---

   private static String extraWindowJson() {
      return windowFragment("nameTagsItems", nameTagsItemsWindow) + windowFragment("entityInstancing", entityInstancingWindow);
   }

   private static String windowFragment(String name, java.util.function.@Nullable Supplier<String> w) {
      if (w == null) {
         return "";
      }
      try {
         return ",\"" + name + "\":" + w.get();
      } catch (Throwable t) {
         return ",\"" + name + "\":{\"error\":\"" + escapeJson(t.toString()) + "\"}";
      }
   }

   private static void flushWindowLine(long now, long allocNow) {
      long heap = usedHeapMb();
      if (heap > heapPeakMb) heapPeakMb = heap;
      long gcNow = totalGcMs();
      long gcDelta = Math.max(0L, gcNow - windowGcStartMs);
      double allocMb = Math.max(0L, allocNow - windowAllocStartBytes) / (1024.0 * 1024.0);
      double gpuAvgMs = windowGpuFrames > 0L ? (windowGpuNs / (double)windowGpuFrames) / 1_000_000.0 : -1.0;
      long tSec = (now - sessionStartNs) / 1_000_000_000L;

      if (WINDOW_LINES.size() < 360) {
         StringBuilder ph = new StringBuilder(256).append('{');
         for (int i = 0; i < ProfPhases.COUNT; i++) {
            if (WINDOW_PHASE_NS[i] >= 50_000L) {
               if (ph.length() > 1) {
                  ph.append(',');
               }
               ph.append('"').append(ProfPhases.NAMES[i]).append("\":").append(String.format(Locale.ROOT, "%.2f", WINDOW_PHASE_NS[i] / 1e6));
            }
         }
         ph.append('}');
         java.util.function.Supplier<String> cbw = chunkBuildWindowJson;
         String cbWin = "null";
         if (cbw != null) {
            try { cbWin = cbw.get(); } catch (Throwable t) { cbWin = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         }
         String wo = "null";
         java.util.function.Supplier<String> woWin = worldOverlaysWindowJson;
         if (woWin != null) {
            try { wo = woWin.get(); } catch (Throwable t) { Aeterna.LOG.warn("[Aeterna][Prof] worldOverlays window json failed: {}", t.toString()); }
         }
         WINDOW_LINES.add(String.format(
            Locale.ROOT,
            "{\"type\":\"win\",\"t\":%d,\"frames\":%d,\"gpuAvgMs\":%.3f,\"allocMB\":%.1f,\"heapMB\":%d,\"gcMs\":%d,\"vmaCreates\":%d,\"draws\":%d,\"waitUs\":%.1f,\"submitUs\":%.1f,\"focused\":%s,\"drv\":%s,\"phaseMs\":%s,\"wo\":%s,\"chunkBuild\":%s,\"ctx\":\"%s\"%s}",
            tSec, windowFrames, gpuAvgMs, allocMb, heap, gcDelta, windowVmaCreates, windowDraws,
            windowFrames == 0 ? 0.0 : windowWaitNs / 1e3 / windowFrames, windowFrames == 0 ? 0.0 : windowSubmitNs / 1e3 / windowFrames,
            Minecraft.getInstance().isWindowActive(), driverWindowJson(), ph, wo, cbWin, escapeJson(cachedFullContext), extraWindowJson()
         ));
         java.util.function.Supplier<String> tdw = terrainDrawWindow;
         if (tdw != null) {
            String line = WINDOW_LINES.removeLast();
            String field;
            try { field = tdw.get(); } catch (Throwable t) { field = "{\"error\":\"" + escapeJson(t.toString()) + "\"}"; }
            WINDOW_LINES.add(line.substring(0, line.length() - 1) + ",\"terrainDraw\":" + field + "}");
         }
         // per-second GUI cache counters ("gui")
         {
            String line = WINDOW_LINES.removeLast();
            String field;
            try { field = io.github.aeterna.gui.GuiWaveStats.windowJson(); } catch (Throwable t) { field = "{\"error\":\"" + escapeJson(t.toString()) + "\"}"; }
            WINDOW_LINES.add(line.substring(0, line.length() - 1) + ",\"gui\":" + field + "}");
         }
      }
      Arrays.fill(WINDOW_PHASE_NS, 0L);

      windowStartNs = now;
      windowFrames = 0L;
      windowAllocStartBytes = allocNow;
      windowGcStartMs = gcNow;
      windowVmaCreates = 0L;
      windowDraws = 0L;
      windowGpuNs = 0L;
      windowGpuFrames = 0L;
      windowWaitNs = 0L;
      windowSubmitNs = 0L;
      DriverStats.snapshot(DRV_WINDOW);
   }

   // Per-second driver line: submits/frame, cmd buffers/submit, driver-only submit us, real semaphore waits, present/acquire,
   // swapchain mode/images and recreates in the window. submitUs above is exclusive of the frames-in-flight wait since this build;
   // drv.submitInclUs is the old (inclusive) number for comparison with earlier profiles.
   private static String driverWindowJson() {
      DriverStats.snapshot(DRV_NOW);
      long[] n = DRV_NOW;
      long[] f = DRV_WINDOW;
      return String.format(Locale.ROOT,
         "{\"presents\":%d,\"submitsPerFrame\":%.2f,\"cmdBufsPerSubmit\":%.2f,\"drvSubmitUs\":%.1f,\"drvSubmitUsPerCall\":%.1f,\"submitInclUs\":%.1f,\"submitExclUs\":%.1f,"
            + "\"semWaitsPerFrame\":%.2f,\"semWaitUs\":%.1f,\"awaitFastPct\":%.0f,\"fenceAwaits\":%d,\"presentUs\":%.1f,\"acquireUs\":%.1f,\"subopt\":%d,\"ood\":%d,"
            + "\"recreates\":%d,\"mode\":\"%s\",\"images\":%d,\"submitHist\":%s}",
         DriverStats.d(n, f, DriverStats.PRESENTS), DriverStats.perFrame(n, f, DriverStats.QUEUE_SUBMITS),
         DriverStats.ratio(n, f, DriverStats.CMD_BUFFERS, DriverStats.QUEUE_SUBMITS),
         DriverStats.usPerFrame(n, f, DriverStats.DRIVER_SUBMIT_NS), DriverStats.usPerCall(n, f, DriverStats.DRIVER_SUBMIT_NS, DriverStats.QUEUE_SUBMITS),
         DriverStats.usPerFrame(n, f, DriverStats.ENC_SUBMIT_INCL_NS), DriverStats.usPerFrame(n, f, DriverStats.ENC_SUBMIT_EXCL_NS),
         DriverStats.perFrame(n, f, DriverStats.SEM_WAIT_CALLS), DriverStats.usPerFrame(n, f, DriverStats.SEM_WAIT_NS),
         DriverStats.pct(DriverStats.d(n, f, DriverStats.AWAIT_FAST), DriverStats.d(n, f, DriverStats.AWAIT_CALLS)),
         DriverStats.d(n, f, DriverStats.FENCE_AWAITS), DriverStats.usPerFrame(n, f, DriverStats.PRESENT_NS), DriverStats.usPerFrame(n, f, DriverStats.ACQUIRE_NS),
         DriverStats.d(n, f, DriverStats.PRESENT_SUBOPTIMAL), DriverStats.d(n, f, DriverStats.PRESENT_OUT_OF_DATE), DriverStats.d(n, f, DriverStats.SWAPCHAIN_RECREATES),
         DriverStats.presentMode, DriverStats.imageCount, DriverStats.histJson(n, f, DriverStats.H_SUBMIT, DriverStats.HIST_BUCKETS)
      );
   }

   private static void finishSession(@Nullable FabricClientCommandSource source) {
      active = false;
      writeFiles(source, true);
      GPU_RING.close();
   }

   private static void snapshotStartCaches() {
      startHudRebuilds = RetainedHudCache.totalRebuilds();
      startHudReuses = RetainedHudCache.totalReuses();
      startVertexHits = VertexReplay.replayed;
      startVertexMisses = VertexReplay.built;
      startRigidUploads = RigidGpuBatchManager.meshUploads;
      startRigidHits = RigidGpuBatchManager.meshHits;
      startRigidDraws = RigidGpuBatchManager.rigidDraws;
      startCellUploads = GpuRegionBatchManager.cellUploads;
      startCellDraws = GpuRegionBatchManager.retainedDraws;
      startItemUploads = ItemGpuBatchManager.meshUploads;
      startItemHits = ItemGpuBatchManager.itemHits;
      startHoloUploads = HologramGpuBatchManager.meshUploads;
      startHoloDraws = HologramGpuBatchManager.hologramDraws;
      startStateHits = RenderStateCache.hits;
      startStateRebuilt = RenderStateCache.rebuilt;
      startLiveState = io.github.aeterna.LiveStateStats.snapshot();
      RetainedHudCache.resetSchedulerStats();
      io.github.aeterna.gui.HudWaveStats.resetSession();
      io.github.aeterna.gui.GuiWaveStats.resetSession();
      startLayoutHits = TextLayoutCache.hits;
      startLayoutMisses = TextLayoutCache.misses;
      startNameTagHits = NameTagReplay.replayed;
      startNameTagMisses = NameTagReplay.built;
      startSubmitHits = SubmitReplay.replayed;
      startSubmitMisses = SubmitReplay.built;
      startGuiItemHits = GuiItemCache.hits;
      startGuiItemMisses = GuiItemCache.misses;
      startGuiTextHits = GuiTextCache.hits;
      startGuiTextMisses = GuiTextCache.misses;
      startEntitiesSkipped = SpatialVisibilityCache.entitiesSkipped;
      startCellsCulled = SpatialVisibilityCache.cellsCulled;
      startHologramsSkipped = SpatialVisibilityCache.hologramsSkipped;
      startPoolHits = GpuRetainedPool.poolHits;
      startPoolMisses = GpuRetainedPool.poolMisses;
      Arrays.fill(HUD_LAYER_REBUILDS, 0L);
   }

   private static void writeFiles(@Nullable FabricClientCommandSource source, boolean isStop) {
      double durationSec = Math.max(0.001, (System.nanoTime() - sessionStartNs) / 1_000_000_000.0);
      String ts = LocalDateTime.now().format(DateTimeFormatter.ofPattern("MMdd-HHmmss"));
      String summaryName = "aeterna-prof-" + ts + ".summary.json";
      String windowsName = "aeterna-prof-" + ts + ".windows.jsonl";
      if (isStop) {
         Path dir = FabricLoader.getInstance().getGameDir();
         String jfrName = "aeterna-prof-" + ts + ".jfr";
         String jfrSummaryName = "aeterna-prof-" + ts + ".jfr-summary.json";
         jfrStatus = ProfJfr.stopAsync(dir.resolve(jfrName), dir.resolve(jfrSummaryName), durationSec, () -> {
            Minecraft mc = Minecraft.getInstance();
            mc.execute(() -> {
               if (mc.player != null) {
                  mc.player.sendSystemMessage(Component.literal("[Aeterna] Prof JFR attribution ready: " + jfrSummaryName));
               }
            });
         });
      }

      String summaryJson = buildSummaryJson(durationSec);
      List<String> winCopy = new ArrayList<>(WINDOW_LINES);

      long frames = RING.totalFrames();
      double avg = RING.avgMs();
      double p99 = RING.percentileMs(99.0);
      double max = RING.maxMs();
      double gpuAvg = RING.gpuMeasuredFrames > 0L ? (RING.sumGpuTotalNs / (double)RING.gpuMeasuredFrames) / 1_000_000.0 : -1.0;
      double allocRate = (totalAllocBytes / (1024.0 * 1024.0)) / durationSec;
      String chatLine = String.format(
         Locale.ROOT,
         "[Aeterna] Prof %s: %d frames (%.1fs) | avg=%.2fms (%.0f FPS) p99=%.2fms max=%.2fms | gpu=%.2fms | alloc=%.0fMB/s | saved %s",
         isStop ? "saved" : "dump", frames, durationSec, avg, avg > 0 ? 1000.0 / avg : 0.0, p99, max, gpuAvg, allocRate, summaryName
      );
      lastOutputSummaryName = summaryName;
      lastChatSummary = chatLine;

      Path gameDir = FabricLoader.getInstance().getGameDir();
      Util.ioPool().execute(() -> {
         try {
            Files.writeString(gameDir.resolve(summaryName), summaryJson, StandardCharsets.UTF_8);
            try (BufferedWriter bw = Files.newBufferedWriter(gameDir.resolve(windowsName), StandardCharsets.UTF_8)) {
               for (String line : winCopy) {
                  bw.write(line);
                  bw.newLine();
               }
            }
         } catch (IOException ex) {
            Aeterna.LOG.warn("[Aeterna][Prof] Failed to write profile files: {}", ex.toString());
         }
      });

      if (source != null) {
         source.sendFeedback(Component.literal(chatLine));
      } else {
         Minecraft mc = Minecraft.getInstance();
         mc.execute(() -> {
            if (mc.player != null) {
               mc.player.sendSystemMessage(Component.literal(chatLine));
            }
         });
      }
   }

   private static String buildSummaryJson(double durationSec) {
      long n = Math.max(1L, RING.totalFrames());
      long gn = Math.max(1L, RING.gpuMeasuredFrames);
      FabricLoader fl = FabricLoader.getInstance();
      String gpuName = "unknown";
      String driver = "unknown";
      try {
         DeviceInfo info = RenderSystem.getDevice().getDeviceInfo();
         gpuName = info.name();
         driver = info.driverInfo();
      } catch (Throwable ignored) {
      }

      StringBuilder sb = new StringBuilder(8192);
      sb.append("{\n  \"schemaVersion\": 2,\n");
      sb.append(String.format(Locale.ROOT,
         "  \"meta\": {\"gpu\": \"%s\", \"driver\": \"%s\", \"durationSec\": %.3f, \"totalFrames\": %d, \"gpuMeasuredFrames\": %d, \"droppedGpuFrames\": %d, \"mods\": {\"sodium\": %s, \"polydium\": %s, \"immediatelyfast\": %s, \"obe\": %s, \"moreculling\": %s}},\n",
         escapeJson(gpuName), escapeJson(driver), durationSec, RING.totalFrames(), RING.gpuMeasuredFrames, GPU_RING.droppedFrames(),
         fl.isModLoaded("sodium"), fl.isModLoaded("polydium"), fl.isModLoaded("immediatelyfast"), fl.isModLoaded("obe"), fl.isModLoaded("moreculling")
      ));

      sb.append(String.format(Locale.ROOT,
         "  \"frameTimesMs\": {\"avg\": %.3f, \"p50\": %.3f, \"p95\": %.3f, \"p99\": %.3f, \"p999\": %.3f, \"max\": %.3f, \"ge2ms\": %d, \"ge2msPct\": %.2f, \"ge5ms\": %d, \"ge10ms\": %d, \"ge16ms\": %d},\n",
         RING.avgMs(), RING.percentileMs(50.0), RING.percentileMs(95.0), RING.percentileMs(99.0), RING.percentileMs(99.9), RING.maxMs(),
         RING.ge2msCount(), 100.0 * RING.ge2msCount() / n, RING.ge5msCount(), RING.ge10msCount(), RING.ge16msCount()
      ));

      sb.append(String.format(Locale.ROOT,
         "  \"cpuPhasesAvgMs\": {\"tick\": %.4f, \"pollEvents\": %.4f, \"extractWorld\": %.4f, \"extractGui\": %.4f, \"worldSubmit\": %.4f, \"hudCapture\": %.4f, \"guiRender\": %.4f, \"presentBlit\": %.4f, \"presentWait\": %.4f, \"presentSubmit\": %.4f},\n",
         nsToAvgMs(RING.sumTickNs, n), nsToAvgMs(RING.sumPollEventsNs, n), nsToAvgMs(RING.sumExtractWorldNs, n),
         nsToAvgMs(RING.sumExtractGuiNs, n), nsToAvgMs(RING.sumWorldSubmitNs, n), nsToAvgMs(RING.sumHudCaptureNs, n),
         nsToAvgMs(RING.sumGuiRenderNs, n), nsToAvgMs(RING.sumPresentBlitNs, n), nsToAvgMs(RING.sumPresentWaitNs, n),
         nsToAvgMs(RING.sumPresentSubmitNs, n)
      ));

      sb.append("  \"gpuPasses\": {\n");
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         sb.append(String.format(Locale.ROOT,
            "    \"%s\": {\"gpuAvgUs\": %.2f, \"cpuSubmitAvgUs\": %.2f, \"drawsAvg\": %.2f, \"instancedAvg\": %.2f, \"multiDrawsAvg\": %.2f, \"indirectDrawsAvg\": %.2f, \"vertsAvg\": %.1f, \"indicesAvg\": %.1f, \"pipelineBindsAvg\": %.2f, \"uniformBindsAvg\": %.2f, \"textureBindsAvg\": %.2f, \"scissorsAvg\": %.2f, \"passOpensAvg\": %.2f}%s\n",
            ProfPassBucket.NAMES[i],
            RING.gpuMeasuredFrames > 0L ? (RING.sumGpuPassNs[i] / (double)gn) / 1000.0 : -1.0,
            (RING.sumCpuPassNs[i] / (double)n) / 1000.0,
            RING.sumDraws[i] / (double)n, RING.sumInstancedDraws[i] / (double)n,
            RING.sumMultiDraws[i] / (double)n, RING.sumIndirectDraws[i] / (double)n,
            RING.sumVertices[i] / (double)n, RING.sumIndices[i] / (double)n,
            RING.sumPipelineBinds[i] / (double)n, RING.sumUniformWrites[i] / (double)n,
            RING.sumTextureBinds[i] / (double)n, RING.sumScissorChanges[i] / (double)n,
            RING.sumRenderPassOpens[i] / (double)n,
            i + 1 < ProfPassBucket.COUNT ? "," : ""
         ));
      }
      sb.append("  },\n");

      sb.append(String.format(Locale.ROOT,
         "  \"gpuMemoryAndSync\": {\"vmaCreates\": %d, \"vmaCreateTotalMs\": %.3f, \"vmaBytes\": %d, \"stagingUploads\": %d, \"stagingMBps\": %.2f, \"vkWaitSemaphoresAvgUs\": %.2f, \"vkAcquireAvgUs\": %.2f, \"vkSubmitAvgUs\": %.2f, \"vkPresentAvgUs\": %.2f},\n",
         RING.sumVmaCreates, RING.sumVmaCreateNs / 1_000_000.0, RING.sumVmaBytes,
         RING.sumStagingUploads, (RING.sumStagingBytes / (1024.0 * 1024.0)) / durationSec,
         (RING.sumVkWaitSemaphoresNs / (double)n) / 1000.0, (RING.sumVkAcquireNs / (double)n) / 1000.0,
         (RING.sumVkSubmitNs / (double)n) / 1000.0, (RING.sumVkPresentNs / (double)n) / 1000.0
      ));

      long gcCountDelta = Math.max(0L, totalGcCount() - startGcCount);
      long gcMsDelta = Math.max(0L, totalGcMs() - startGcMs);
      sb.append(String.format(Locale.ROOT,
         "  \"gcAndAlloc\": {\"renderThreadAllocMBps\": %.2f, \"heapStartMB\": %d, \"heapEndMB\": %d, \"heapPeakMB\": %d, \"gcCount\": %d, \"gcTotalMs\": %d, \"directMemMB\": %d},\n",
         (totalAllocBytes / (1024.0 * 1024.0)) / durationSec, heapStartMb, usedHeapMb(), heapPeakMb, gcCountDelta, gcMsDelta, directMemMb()
      ));

      sb.append(String.format(Locale.ROOT,
         "  \"caches\": {\"retainedHud\": {\"rebuilds\": %d, \"reuses\": %d, \"byLayer\": {\"hotbar\": %d, \"thirdParty\": %d, \"engStatic\": %d, \"engFast\": %d, \"staticPackets\": %d, \"engSlow\": %d}}, \"stateCache\": {\"hits\": %d, \"rebuilt\": %d}, \"vertexReplay\": {\"hits\": %d, \"misses\": %d}, \"submitReplay\": {\"hits\": %d, \"misses\": %d}, \"textLayout\": {\"hits\": %d, \"misses\": %d}, \"nameTag\": {\"hits\": %d, \"misses\": %d}, \"guiItem\": {\"hits\": %d, \"misses\": %d}, \"guiText\": {\"hits\": %d, \"misses\": %d}, \"rigidGpu\": {\"uploads\": %d, \"hits\": %d, \"draws\": %d}, \"regionGpu\": {\"uploads\": %d, \"draws\": %d}, \"itemGpu\": {\"uploads\": %d, \"hits\": %d}, \"hologramGpu\": {\"uploads\": %d, \"draws\": %d}, \"gpuPool\": {\"liveBytes\": %d, \"liveBuffers\": %d, \"pooledBytes\": %d, \"pooledBuffers\": %d, \"hits\": %d, \"misses\": %d, \"pendingRetire\": %d}, \"spatialCull\": {\"entitiesSkipped\": %d, \"cellsCulled\": %d, \"hologramsSkipped\": %d}},\n",
         RetainedHudCache.totalRebuilds() - startHudRebuilds, RetainedHudCache.totalReuses() - startHudReuses,
         HUD_LAYER_REBUILDS[0], HUD_LAYER_REBUILDS[1], HUD_LAYER_REBUILDS[2], HUD_LAYER_REBUILDS[3], HUD_LAYER_REBUILDS[4], HUD_LAYER_REBUILDS[5],
         RenderStateCache.hits - startStateHits, RenderStateCache.rebuilt - startStateRebuilt,
         VertexReplay.replayed - startVertexHits, VertexReplay.built - startVertexMisses,
         SubmitReplay.replayed - startSubmitHits, SubmitReplay.built - startSubmitMisses,
         TextLayoutCache.hits - startLayoutHits, TextLayoutCache.misses - startLayoutMisses,
         NameTagReplay.replayed - startNameTagHits, NameTagReplay.built - startNameTagMisses,
         GuiItemCache.hits - startGuiItemHits, GuiItemCache.misses - startGuiItemMisses,
         GuiTextCache.hits - startGuiTextHits, GuiTextCache.misses - startGuiTextMisses,
         RigidGpuBatchManager.meshUploads - startRigidUploads, RigidGpuBatchManager.meshHits - startRigidHits, RigidGpuBatchManager.rigidDraws - startRigidDraws,
         GpuRegionBatchManager.cellUploads - startCellUploads, GpuRegionBatchManager.retainedDraws - startCellDraws,
         ItemGpuBatchManager.meshUploads - startItemUploads, ItemGpuBatchManager.itemHits - startItemHits,
         HologramGpuBatchManager.meshUploads - startHoloUploads, HologramGpuBatchManager.hologramDraws - startHoloDraws,
         GpuRetainedPool.liveBytes(), GpuRetainedPool.liveBuffers(), GpuRetainedPool.pooledBytes(), GpuRetainedPool.pooledBuffers(),
         GpuRetainedPool.poolHits - startPoolHits, GpuRetainedPool.poolMisses - startPoolMisses, GpuRetainedPool.pendingRetireCount(),
         SpatialVisibilityCache.entitiesSkipped - startEntitiesSkipped, SpatialVisibilityCache.cellsCulled - startCellsCulled, SpatialVisibilityCache.hologramsSkipped - startHologramsSkipped
      ));

      DriverStats.snapshot(DRV_NOW);
      sb.append("  \"polydiumOverlap\": ").append(io.github.aeterna.PolydiumProbe.toJson()).append(",\n");
      sb.append("  \"blockEntityFilter\": ").append(io.github.aeterna.residency.BlockEntityFilter.toJson()).append(",\n");
      sb.append("  \"tunables\": ").append(io.github.aeterna.Tunables.toJson()).append(",\n");
      sb.append("  \"profNamesDropped\": ").append(droppedNames).append(",\n");
      sb.append("  \"driverSync\": ").append(DriverStats.toJson(DRV_NOW, DRV_SESSION)).append(",\n");
      sb.append("  \"entityStates\": ").append(io.github.aeterna.LiveStateStats.toJson(startLiveState)).append(",\n");
      sb.append("  \"hudScheduler\": ").append(RetainedHudCache.schedulerJson()).append(",\n");
      sb.append("  \"hudWave\": ").append(io.github.aeterna.gui.HudWaveStats.toJson()).append(",\n");
      sb.append("  \"guiWave\": ").append(io.github.aeterna.gui.GuiWaveStats.toJson()).append(",\n");

      // Frame window phases outside the core counters (runTick packets/tasks, renderFrame bookkeeping, end of frame)
      sb.append("  \"framePhases\": {");
      for (int i = 0; i < ProfPhases.COUNT; i++) {
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT,
            "\"%s\": {\"avgMs\": %.4f, \"maxMs\": %.3f, \"totalMs\": %.1f, \"allocKBPerFrame\": %.2f, \"allocMB\": %.1f}",
            ProfPhases.NAMES[i], nsToAvgMs(PHASES.sumNs[i], n), PHASES.maxNs[i] / 1e6, PHASES.sumNs[i] / 1e6,
            PHASES.sumAlloc[i] / 1024.0 / n, PHASES.sumAlloc[i] / 1048576.0
         ));
      }
      sb.append("},\n");
      sb.append("  \"phaseHooksSeen\": [");
      boolean firstHook = true;
      for (int i = 0; i < ProfPhases.COUNT; i++) {
         if ((phaseHooksSeen & (1 << i)) != 0) {
            if (!firstHook) sb.append(", ");
            sb.append('"').append(ProfPhases.NAMES[i]).append('"');
            firstHook = false;
         }
      }
      sb.append("],\n");

      long[] warmNow = new long[START_WARM_POOL.length];
      snapshotWarmPool(warmNow);
      sb.append(String.format(Locale.ROOT,
         "  \"stagedBufferWarmPool\": {\"ttlEvictions\": %d, \"ttlEvictedKB\": %d, \"capacityEvictions\": %d, \"capacityEvictedKB\": %d, \"oversizeRejects\": %d, \"warmHits\": %d, \"warmMisses\": %d, \"config\": {\"maxBuffers\": %d, \"maxBytes\": %d, \"idleTtlMs\": %d}},\n",
         warmNow[0] - START_WARM_POOL[0], (warmNow[1] - START_WARM_POOL[1]) >> 10, warmNow[2] - START_WARM_POOL[2], (warmNow[3] - START_WARM_POOL[3]) >> 10,
         warmNow[4] - START_WARM_POOL[4], warmNow[5] - START_WARM_POOL[5], warmNow[6] - START_WARM_POOL[6],
         io.github.aeterna.gpu.StagedBufferWarmPool.MAX_BUFFERS, io.github.aeterna.gpu.StagedBufferWarmPool.MAX_BYTES,
         io.github.aeterna.gpu.StagedBufferWarmPool.IDLE_TTL_NS / 1_000_000L
      ));

      sb.append("  \"jfr\": ").append(jfrStatus).append(",\n");

      long vf = Math.max(1L, SpatialVisibilityCache.filterFrames - START_VIS[0]);
      sb.append(String.format(Locale.ROOT, "  \"visibility\": {\"entitiesPerFrame\": %.1f, \"survivorsPerFrame\": %.1f, \"ecHideRechecksSkipped\": %d, \"ecHideFallbacks\": %d, \"counters\": %s},\n",
         (SpatialVisibilityCache.filterInput - START_VIS[1]) / (double)vf, (SpatialVisibilityCache.filterSurvivors - START_VIS[2]) / (double)vf,
         SpatialVisibilityCache.ecHideRechecksSkipped, SpatialVisibilityCache.ecHideFallbacks, io.github.aeterna.culling.VisWave.profJson()));
      sb.append(String.format(Locale.ROOT, "  \"levelSwapCoalescer\": {\"enabled\": %s, \"deferred\": %d, \"applied\": %d, \"skippedIntermediate\": %d, \"dirtyDropped\": %d},\n",
         Aeterna.coalesceLevelSwaps, io.github.aeterna.LevelSwapCoalescer.deferred - START_COALESCER[0],
         io.github.aeterna.LevelSwapCoalescer.applied - START_COALESCER[1], io.github.aeterna.LevelSwapCoalescer.skippedIntermediate - START_COALESCER[2],
         io.github.aeterna.LevelSwapCoalescer.dirtyDropped - START_COALESCER[3]));

      List<Map.Entry<Class<?>, long[]>> packets = new ArrayList<>(PACKET_TIMINGS.entrySet());
      packets.sort(Comparator.comparingLong((Map.Entry<Class<?>, long[]> e) -> e.getValue()[1]).reversed());
      sb.append("  \"topPackets\": [");
      for (int i = 0, pn = Math.min(30, packets.size()); i < pn; i++) {
         var e = packets.get(i);
         long[] v = e.getValue();
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT, "\n    {\"type\": \"%s\", \"count\": %d, \"totalMs\": %.2f, \"avgUs\": %.2f, \"maxMs\": %.3f}",
            escapeJson(e.getKey().getSimpleName()), v[0], v[1] / 1e6, v[0] == 0 ? 0.0 : v[1] / 1e3 / v[0], v[2] / 1e6));
      }
      sb.append("\n  ],\n");

      List<ProfEvents.Event> events = ProfEvents.all();
      sb.append("  \"eventsDropped\": ").append(ProfEvents.dropped()).append(",\n");
      sb.append("  \"events\": [");
      for (int i = 0; i < events.size(); i++) {
         ProfEvents.Event e = events.get(i);
         if (i > 0) sb.append(",");
         sb.append(String.format(Locale.ROOT, "\n    {\"frame\": %d, \"tMs\": %.1f, \"type\": \"%s\", \"detail\": \"%s\", \"stack\": \"%s\"}",
            e.frame(), e.tMs(), escapeJson(e.type()), escapeJson(e.detail()), escapeJson(e.stack())));
      }
      sb.append("\n  ],\n");

      // Top 15 VMA buffer create labels
      List<Map.Entry<String, long[]>> vmaLabels = new ArrayList<>(VMA_LABELS.entrySet());
      vmaLabels.sort(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[1]).reversed());
      sb.append("  \"topVmaLabels\": [");
      int vLimit = Math.min(15, vmaLabels.size());
      for (int i = 0; i < vLimit; i++) {
         var e = vmaLabels.get(i);
         long[] v = e.getValue();
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT, "{\"label\": \"%s\", \"creates\": %d, \"bytes\": %d}", escapeJson(e.getKey()), v[0], v[1]));
      }
      sb.append("],\n");

      java.util.function.Supplier<String> tw = tickWaveJson;
      if (tw != null) {
         String twJson;
         try { twJson = tw.get(); } catch (Throwable t) { twJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         sb.append("  \"tickWave\": ").append(twJson).append(",\n");
      }
      java.util.function.Supplier<String> wo = worldOverlaysJson;
      if (wo != null) {
         String woJson;
         try { woJson = wo.get(); } catch (Throwable t) { woJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         sb.append("  \"worldOverlays\": ").append(woJson).append(",\n");
      }
      java.util.function.Supplier<String> td = terrainDrawJson;
      if (td != null) {
         String tdJson;
         try { tdJson = td.get(); } catch (Throwable t) { tdJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         sb.append("  \"terrainDraw\": ").append(tdJson).append(",\n");
      }

      java.util.function.Supplier<String> cb = chunkBuildJson;
      if (cb != null) {
         String cbJson;
         try { cbJson = cb.get(); } catch (Throwable t) { cbJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         sb.append("  \"chunkBuild\": ").append(cbJson).append(",\n");
      }

      java.util.function.Supplier<String> nti = nameTagsItemsJson;
      if (nti != null) {
         String ntiJson;
         try { ntiJson = nti.get(); } catch (Throwable t) { ntiJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         sb.append("  \"nameTagsItems\": ").append(ntiJson).append(",\n");
      }

      java.util.function.Supplier<String> ei = entityInstancingJson;
      if (ei != null) {
         String eiJson;
         try { eiJson = ei.get(); } catch (Throwable t) { eiJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         sb.append("  \"entityInstancing\": ").append(eiJson).append(",\n");
      }

      // entity audit wave: Mob Smoothness (per-type steps, retargeted handlers) and the replay gate (cumulative, with attribution)
      String msJson;
      try { msJson = io.github.aeterna.MobInterpolation.json(); } catch (Throwable t) { msJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
      sb.append("  \"mobSmoothness\": ").append(msJson).append(",\n");
      String rgJson;
      try {
         String gate = io.github.aeterna.LiveStateStats.replayJson();
         rgJson = gate.substring(0, gate.length() - 1) + ", \"liveHashes\": " + io.github.aeterna.StateKey.liveHashes
            + ", \"walk\": " + io.github.aeterna.StateKey.walkJson()
            + ", \"routing\": " + io.github.aeterna.ReplayRoute.summaryJson()
            + ", \"topFirstChanged\": \"" + escapeJson(io.github.aeterna.StateKey.topMissesAll(12)) + "\", \"profilePending\": "
            + io.github.aeterna.ItemAppearanceCache.profilePending + "}";
      } catch (Throwable t) { rgJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
      sb.append("  \"replayGate\": ").append(rgJson).append(",\n");

      java.util.function.Supplier<String> hw = hookWaveJson;
      if (hw != null) {
         String hwJson;
         try { hwJson = hw.get(); } catch (Throwable t) { hwJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
         sb.append("  \"hookWave\": ").append(hwJson).append(",\n");
      }

      // Top 15 EngineerClient modules by total (tick + render + other event) time
      List<Map.Entry<Class<?>, long[]>> mods = new ArrayList<>(MODULE_TIMINGS.entrySet());
      mods.sort(Comparator.comparingLong((Map.Entry<Class<?>, long[]> e) -> e.getValue()[0] + e.getValue()[2] + e.getValue()[4]).reversed());
      sb.append("  \"topModules\": [");
      int mLimit = Math.min(15, mods.size());
      for (int i = 0; i < mLimit; i++) {
         var e = mods.get(i);
         long[] v = e.getValue();
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT,
            "{\"name\": \"%s\", \"tickTotalMs\": %.3f, \"tickMaxMs\": %.3f, \"renderTotalMs\": %.3f, \"renderMaxMs\": %.3f, \"eventTotalMs\": %.3f, \"eventMaxMs\": %.3f}",
            escapeJson(e.getKey().getSimpleName()), v[0] / 1e6, v[1] / 1e6, v[2] / 1e6, v[3] / 1e6, v[4] / 1e6, v[5] / 1e6
         ));
      }
      sb.append("],\n");

      // Top 15 HUD widgets triggering cache rebuilds
      List<Map.Entry<String, long[]>> hudWidgets = new ArrayList<>(HUD_WIDGET_CHANGES.entrySet());
      hudWidgets.sort(Comparator.comparingLong((Map.Entry<String, long[]> e) -> e.getValue()[0]).reversed());
      sb.append("  \"topHudRebuilders\": [");
      int hLimit = Math.min(15, hudWidgets.size());
      for (int i = 0; i < hLimit; i++) {
         var e = hudWidgets.get(i);
         if (i > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT, "{\"name\": \"%s\", \"changes\": %d}", escapeJson(e.getKey()), e.getValue()[0]));
      }
      sb.append("],\n");

      // By context
      sb.append("  \"byContext\": {");
      int ci = 0;
      for (var e : RING.byContext.entrySet()) {
         FrameRecordRing.ContextStats cs = e.getValue();
         if (ci++ > 0) sb.append(", ");
         sb.append(String.format(Locale.ROOT,
            "\"%s\": {\"frames\": %d, \"avgMs\": %.3f, \"maxMs\": %.3f, \"ge2ms\": %d, \"gpuAvgMs\": %.3f}",
            escapeJson(e.getKey()), cs.frames, cs.frames > 0 ? (cs.totalNs / (double)cs.frames) / 1e6 : 0.0,
            cs.maxNs / 1e6, cs.ge2ms, cs.gpuFrames > 0 ? (cs.gpuTotalNs / (double)cs.gpuFrames) / 1e6 : -1.0
         ));
      }
      sb.append("},\n");

      // Worst frames
      sb.append("  \"worstFrames\": [\n");
      for (int i = 0; i < RING.worstFrames.size(); i++) {
         FrameRecordRing.WorstFrame w = RING.worstFrames.get(i);
         long phaseExtra = 0L;
         StringBuilder ph = new StringBuilder(128).append('{');
         StringBuilder pa = new StringBuilder(128).append('{');
         for (int p = 0; p < ProfPhases.COUNT; p++) {
            if (!ProfPhases.NESTED_IN_CORE[p]) {
               phaseExtra += w.phaseNs()[p];
            }
            if (w.phaseNs()[p] >= 20_000L) {
               if (ph.length() > 1) ph.append(", ");
               ph.append('"').append(ProfPhases.NAMES[p]).append("\": ").append(String.format(Locale.ROOT, "%.3f", w.phaseNs()[p] / 1e6));
            }
            if (w.phaseAlloc()[p] >= 64L * 1024L) {
               if (pa.length() > 1) pa.append(", ");
               pa.append('"').append(ProfPhases.NAMES[p]).append("\": ").append(w.phaseAlloc()[p] >> 10);
            }
         }
         ph.append('}');
         pa.append('}');
         long accountedNs = w.tickNs() + w.extractWorldNs() + w.extractGuiNs() + w.worldSubmitNs()
            + w.hudCaptureNs() + w.guiRenderNs() + w.presentWaitNs() + w.presentBlitNs() + w.vkSubmitNs() + w.vkPresentNs()
            + w.pollEventsNs() + w.acquireNs() + phaseExtra;
         long unaccountedNs = Math.max(0L, w.durationNs() - accountedNs);
         StringBuilder ev = new StringBuilder(64).append('[');
         for (ProfEvents.Event e : ProfEvents.near(w.frameIndex(), 2L, 1L)) {
            if (ev.length() > 1) ev.append(", ");
            ev.append('"').append(escapeJson(e.type() + " " + e.detail())).append('"');
         }
         ev.append(']');
         sb.append(String.format(Locale.ROOT,
            "    {\"frame\": %d, \"ms\": %.3f, \"tickMs\": %.3f, \"pollMs\": %.3f, \"extractMs\": %.3f, \"extractGuiMs\": %.3f, \"worldMs\": %.3f, \"hudMs\": %.3f, \"waitMs\": %.3f, \"acquireMs\": %.3f, \"blitMs\": %.3f, \"submitMs\": %.3f, \"presentMs\": %.3f, \"vkSubmits\": %d, \"semWaits\": %d, \"phasesMs\": %s, \"unaccountedMs\": %.3f, \"gc\": %d, \"vmaCreates\": %d, \"vma\": \"%s\", \"slowPacket\": \"%s\", \"slowTick\": \"%s\", \"draws\": %d, \"allocKB\": %d, \"phaseAllocKB\": %s, \"hudRebuilt\": \"%s\", \"events\": %s, \"ctx\": \"%s\"}%s\n",
            w.frameIndex(), w.durationNs() / 1e6, w.tickNs() / 1e6, w.pollEventsNs() / 1e6, w.extractWorldNs() / 1e6, w.extractGuiNs() / 1e6,
            w.worldSubmitNs() / 1e6, w.hudCaptureNs() / 1e6, w.presentWaitNs() / 1e6, w.acquireNs() / 1e6, w.presentBlitNs() / 1e6,
            w.vkSubmitNs() / 1e6, w.vkPresentNs() / 1e6, w.vkQueueSubmits(), w.vkSemWaits(), ph, unaccountedNs / 1e6, w.gcCount(),
            w.vmaCreates(), escapeJson(w.vmaDetail()), escapeJson(w.slowPacket()), escapeJson(w.slowTick()), w.draws(), w.allocBytes() >> 10, pa, FrameWatch.formatHudMask(w.hudMask()), ev,
            escapeJson(w.context()), i + 1 < RING.worstFrames.size() ? "," : ""
         ));
      }
      sb.append("  ]\n}\n");
      return sb.toString();
   }

   private static double nsToAvgMs(long totalNs, long frames) {
      return (totalNs / (double)frames) / 1_000_000.0;
   }

   private static String escapeJson(String s) {
      if (s == null) return "";
      return s.replace("\\", "\\\\").replace("\"", "\\\"");
   }
}
