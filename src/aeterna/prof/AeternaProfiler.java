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
   private static long phaseHooksSeen;
   private static String jfrStatus = "{\"available\": false, \"reason\": \"not started\"}";
   private static final long[] START_WARM_POOL = new long[7];
   // Per packet type (render thread): long[3] = { count, totalNs, maxNs }
   private static final IdentityHashMap<Class<?>, long[]> PACKET_TIMINGS = new IdentityHashMap<>(128);
   private static final long[] START_COALESCER = new long[4];
   private static final long[] START_VIS = new long[5];

   // Exact Render-thread allocation tracking via com.sun.management.ThreadMXBean (zero alloc)
   private static final com.sun.management.@Nullable ThreadMXBean SUN_THREAD_MX = resolveSunThreadMx();
   private static final List<GarbageCollectorMXBean> GC_BEANS = ManagementFactory.getGarbageCollectorMXBeans();
   // ZGC/Shenandoah report concurrent work as "... Cycles" next to "... Pauses"; G1 as "G1 Concurrent GC". A cycle does not stop
   // the game: counting it as a pause made worst frames show gc > 0 with no pause behind it.
   private static final boolean[] GC_CONCURRENT = classifyGcBeans();
   private static final long[] GC_SCRATCH = new long[2];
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
   // the same instant in wall-clock ms: window 't' counts from sessionStartNs, JFR stamps wall-clock time, so the analysis
   // tools need this to put JFR samples in the right second (they used the earliest JFR event, up to minutes earlier)
   private static long sessionStartEpochMs;
   private static long sessionEndTargetNs;
   private static long renderThreadId = -1L;
   private static long frameIndex;
   private static long prevFrameStartNs;
   private static long prevAllocBytes;
   private static long totalAllocBytes;
   private static long heapStartMb;
   private static long heapPeakMb;
   private static long startGcCount;
   private static long startGcMs;
   private static long prevGcPauses;
   private static long prevGcCycles;
   private static long startGcPauses;
   private static long startGcPauseMs;
   private static long startGcCycles;
   private static long startGcCycleMs;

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
   // per-window frame durations (for the window's p50/p99/max/jitter; grows by doubling, capacity only)
   private static long[] windowFrameNs = new long[4096];
   private static int windowFrameN;
   // per-window core phases (same order as AbHarness.CORE_NAMES), GPU per pass, packets, uploads, binds
   private static final long[] WINDOW_CORE_NS = new long[AbHarness.CORE_NAMES.length];
   private static final long[] WINDOW_GPASS_NS = new long[ProfPassBucket.COUNT];
   private static long windowPackets;
   private static long windowUploadBytes;
   private static long windowPipelineBinds;
   private static long windowTextureBinds;
   private static long windowGcPauses0;
   private static long windowGcPauseMs0;
   private static long windowGcCycles0;
   private static long windowGcCycleMs0;
   private static boolean sessionAbRun;
   // the profiler's own render-thread time in onFrameStart (includes the window flush); session + current window
   private static long selfFrames;
   private static long selfNs;
   private static long selfMaxNs;
   private static long selfFlushes;
   private static long selfFlushNs;
   private static long selfFlushMaxNs;
   private static long lastFlushNs;
   private static long windowSelfNs;
   private static final List<String> WINDOW_LINES = new ArrayList<>(320);
   // Untimed (manual) sessions keep this many window lines (memory guard, pre-existing number); a timed session keeps one per
   // second of its length. Lines past the cap are counted in windowLinesDropped (summary), never dropped silently.
   private static final int MANUAL_WINDOW_LINE_CAP = 360;
   private static int windowLineCap = MANUAL_WINDOW_LINE_CAP;
   private static long windowLinesDropped;
   // "win" lines kept (the cap counts these; "threads" lines have their own equal share)
   private static int windowWinLines;
   // DriverStats snapshots: session start, window start, frame start (per-frame submit/sem-wait counts for worst frames)
   private static final long[] DRV_SESSION = new long[DriverStats.COUNT];
   private static final long[] DRV_WINDOW = new long[DriverStats.COUNT];
   private static final long[] DRV_NOW = new long[DriverStats.COUNT];
   private static long drvFrameSubmits0;
   private static long drvFrameSemWaits0;

   // Cached context strings (updated once per tick, zero per-frame String alloc)
   private static String cachedContextKey = "none|Unknown";
   private static String cachedFullContext = "none|-1|Unknown";
   // AbHarness context group of cachedContextKey (same update)
   private static int cachedCtxGroup = AbHarness.CTX_OTHER;
   private static @Nullable String lastScreenName;
   private static int lastPlayers = Integer.MIN_VALUE;
   private static int lastAreaHash;

   // Cache snapshots at session start for exact deltas
   private static long startHudRebuilds, startHudReuses;
   private static long startVertexHits, startVertexMisses;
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

   // Engine sections (Tick/Hook Engine, World Overlays, Pack Disabler, Terrain Draw, Chunk Build, Item & Name Tag, Entity Engine):
   // registered by their owners in ProfSections, one line each.

   private static @Nullable String lastOutputSummaryName;
   private static @Nullable String lastThreadsName;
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

   private static boolean[] classifyGcBeans() {
      boolean[] c = new boolean[GC_BEANS.size()];
      for (int i = 0; i < c.length; i++) {
         c[i] = ProfStats.isConcurrentGcBean(GC_BEANS.get(i).getName());
      }
      return c;
   }

   // out[0] = pauses, out[1] = concurrent cycles (counts, or ms when ms is true)
   private static void gcSplit(long[] out, boolean ms) {
      long p = 0L;
      long c = 0L;
      for (int i = 0, n = GC_BEANS.size(); i < n; i++) {
         GarbageCollectorMXBean b = GC_BEANS.get(i);
         long v = ms ? b.getCollectionTime() : b.getCollectionCount();
         if (v > 0L) {
            if (GC_CONCURRENT[i]) {
               c += v;
            } else {
               p += v;
            }
         }
      }
      out[0] = p;
      out[1] = c;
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
      int r = startSession(source, seconds <= 0 ? 0 : Math.min(300, seconds));
      if (r != 0 && io.github.aeterna.Tunables.profFrameWatch && !io.github.aeterna.FrameWatch.isActive()) {
         // N18: stacks sampled inside slow frames (sub-JFR resolution), owned by this session. Not in A/B runs: its stack walks
         // pause the game thread inside slow frames, which A/B measures.
         io.github.aeterna.FrameWatch.start();
         frameWatchSession = io.github.aeterna.FrameWatch.session();
      }
      return r;
   }

   // N18: the frame watch session this prof started (0 = none): stopped at its end only if still that session
   private static int frameWatchSession;

   /** /aeterna prof auto [seconds] [seed]: a timed prof session with the A/B harness randomizing every Performance toggle. */
   public static int startAuto(FabricClientCommandSource source, int seconds, long seed) {
      return startAuto(source, seconds, seed, AbFactors.Scope.ALL, 0);
   }

   /** /aeterna prof auto screen [restart]: the next round of the screening chain (AbScreen), A/B Screen Run Length long. */
   public static int startScreen(FabricClientCommandSource source, boolean restart) {
      java.nio.file.Path dir = FabricLoader.getInstance().getGameDir();
      if (restart) {
         try {
            AbScreen.restart(dir);
         } catch (java.io.IOException ex) {
            source.sendError(Component.literal("[Aeterna] Could not reset the screening chain: " + ex));
            return 0;
         }
      }
      AbScreen.Next n = AbScreen.next(dir);
      AbFactors.Scope sc;
      if (n.round() == 1) {
         sc = new AbFactors.Scope(AbFactors.Mode.SCREEN, java.util.Set.of(), "screen");
      } else {
         java.util.Set<String> keys = AbFactors.expandGroups(n.groups());
         if (keys.isEmpty()) {
            source.sendError(Component.literal("[Aeterna] Screening round 2: the moved groups " + n.groups() + " have no randomizable toggle now. Use /aeterna prof auto screen restart."));
            return 0;
         }
         sc = new AbFactors.Scope(AbFactors.Mode.ONLY, keys, "screen");
         source.sendFeedback(Component.literal("[Aeterna] Screening round 2 (from " + n.from() + "): " + n.groups().size() + " groups -> " + keys.size() + " toggles."));
      }
      return startAuto(source, io.github.aeterna.Tunables.abScreenSeconds, 0L, sc, n.round());
   }

   /** /aeterna prof auto entities: P2.0, only the three entity-pipeline factors, A/B Screen Run Length long. */
   public static int startEntities(FabricClientCommandSource source) {
      return startAuto(source, io.github.aeterna.Tunables.abScreenSeconds, 0L, new AbFactors.Scope(AbFactors.Mode.ONLY, new java.util.LinkedHashSet<>(AbFactors.ENTITY_PRESET), "entities"), 0);
   }

   static int startAuto(FabricClientCommandSource source, int seconds, long seed, AbFactors.Scope sc, int round) {
      if (active) {
         source.sendError(Component.literal("[Aeterna] Profiler is already running. Use /aeterna prof stop."));
         return 0;
      }
      int max = io.github.aeterna.Tunables.abMaxSeconds;
      int want = seconds <= 0 ? io.github.aeterna.Tunables.abSeconds : seconds;
      int sec = Math.max(1, Math.min(max, want));
      String err = AbHarness.prepare(seed, sc, round);
      if (err != null) {
         source.sendError(Component.literal("[Aeterna] A/B run not started: " + err));
         return 0;
      }
      if (startSession(source, sec) == 0) {
         return 0;
      }
      sessionAbRun = true;
      AbHarness.begin(System.nanoTime(), sec, cachedCtxGroup, cachedContextKey);
      source.sendFeedback(Component.literal(String.format(Locale.ROOT,
         "[Aeterna] A/B run (%s%s): %d %s randomized every %d ms for %ds%s. Play normally; settings return to yours at the end.",
         sc.label(), round > 0 ? " round " + round : "", AbHarness.factorCount, sc.mode() == AbFactors.Mode.SCREEN ? "groups" : "toggles", io.github.aeterna.Tunables.abBlockMs, sec, want > max ? " (capped by A/B Max Run)" : "")));
      return 1;
   }

   private static int startSession(FabricClientCommandSource source, int clampedSec) {
      windowLineCap = clampedSec > 0 ? clampedSec + 1 : MANUAL_WINDOW_LINE_CAP;
      windowLinesDropped = 0L;
      windowWinLines = 0;
      RING.reset();
      COUNTERS.resetFrame();
      MODULE_TIMINGS.clear();
      SESSION_EPOCH++;
      HUD_WIDGET_CHANGES.clear();
      VMA_LABELS.clear();
      WINDOW_LINES.clear();
      droppedNames = 0L;

      boolean gpuOk = GPU_RING.init();
      submitsAtStart = SUBMITS.sum();
      long now = System.nanoTime();
      sessionStartNs = now;
      sessionStartEpochMs = System.currentTimeMillis();
      sessionEndTargetNs = clampedSec > 0 ? now + clampedSec * 1_000_000_000L : 0L;
      renderThreadId = Thread.currentThread().threadId();
      frameIndex = 0L;
      prevFrameStartNs = 0L;
      prevAllocBytes = currentThreadAllocBytes();
      totalAllocBytes = 0L;
      heapStartMb = usedHeapMb();
      heapPeakMb = heapStartMb;
      startGcCount = totalGcCount();
      startGcMs = totalGcMs();
      gcSplit(GC_SCRATCH, false);
      startGcPauses = GC_SCRATCH[0];
      startGcCycles = GC_SCRATCH[1];
      prevGcPauses = startGcPauses;
      prevGcCycles = startGcCycles;
      windowGcPauses0 = startGcPauses;
      windowGcCycles0 = startGcCycles;
      gcSplit(GC_SCRATCH, true);
      startGcPauseMs = GC_SCRATCH[0];
      startGcCycleMs = GC_SCRATCH[1];
      windowGcPauseMs0 = startGcPauseMs;
      windowGcCycleMs0 = startGcCycleMs;
      resetWindowExtras();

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
      GpuTimeline.start();
      GpuTimeline.snapshot(GTL_SESSION);
      GpuTimeline.snapshot(GTL_WINDOW);
      drvFrameSubmits0 = DriverStats.total(DriverStats.QUEUE_SUBMITS);
      drvFrameSemWaits0 = DriverStats.total(DriverStats.SEM_WAIT_CALLS);
      PHASES.reset();
      Arrays.fill(WINDOW_PHASE_NS, 0L);
      phaseHooksSeen = 0L;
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
      ProfSections.startAll();
      ProfSettings.start();
      ProfThreads.start();
      sessionAbRun = false;
      selfFrames = 0L;
      selfNs = 0L;
      selfMaxNs = 0L;
      selfFlushes = 0L;
      selfFlushNs = 0L;
      selfFlushMaxNs = 0L;
      Arrays.fill(FLUSH_PART_NS, 0L);
      Arrays.fill(FLUSH_PART_MAX_NS, 0L);
      ProfSections.resetWindowTiming();
      lastFlushNs = 0L;
      active = true;
      // engines that count only while profiling (Hook/Tick Engine bus stats, PostGuard) follow the change signal, never a per-tick read
      com.adm.events.core.SubscribeWhile.changed();
      ProfJfr.start();
      jfrStatus = io.github.aeterna.Tunables.profJfr ? "{\"available\": true, \"state\": \"recording\"}"
         : "{\"available\": false, \"reason\": \"off (Render Engine > Tuning > Prof JFR)\"}";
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
         "[Aeterna] Profiler running %.1fs | frames=%d avg=%.2fms p99=%.2fms | gpuHarvested=%d dropped=%d partial=%d passesDropped=%d",
         elapsed, RING.totalFrames(), RING.avgMs(), RING.percentileMs(99.0),
         GPU_RING.harvestedFrames(), GPU_RING.droppedFrames(), GPU_RING.partialFrames(), GPU_RING.pairsDropped()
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

   public static void onDeviceClose() {
      active = false;
      ProfThreads.stopNow();
      AbHarness.abort("deviceClose");
      GPU_RING.close();
      GpuTimeline.stop();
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
         phaseHooksSeen |= 1L << phase;
      }
   }

   // A phase whose caller already timed itself (no allocation figure).
   public static void phaseAddNs(int phase, long ns) {
      if (active && onRenderThread()) {
         PHASES.add(phase, ns);
         phaseHooksSeen |= 1L << phase;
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
         + " spatialCulling=" + Aeterna.spatialCulling;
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
         gcSplit(GC_SCRATCH, false);
         int framePauses = (int)Math.max(0L, GC_SCRATCH[0] - prevGcPauses);
         int frameCycles = (int)Math.max(0L, GC_SCRATCH[1] - prevGcCycles);
         prevGcPauses = GC_SCRATCH[0];
         prevGcCycles = GC_SCRATCH[1];

         long drvSubmits = DriverStats.total(DriverStats.QUEUE_SUBMITS);
         long drvSemWaits = DriverStats.total(DriverStats.SEM_WAIT_CALLS);
         COUNTERS.vkQueueSubmits = (int)(drvSubmits - drvFrameSubmits0);
         COUNTERS.vkSemWaits = (int)(drvSemWaits - drvFrameSemWaits0);
         drvFrameSubmits0 = drvSubmits;
         drvFrameSemWaits0 = drvSemWaits;
         RING.recordFrame(frameIndex, durationNs, COUNTERS, PHASES, frameAlloc, framePauses, frameCycles, cachedContextKey, cachedFullContext,
            Minecraft.getInstance().isWindowActive());
         if (AbHarness.running) {
            AbHarness.onFrame(prevFrameStartNs, now, durationNs, frameAlloc, COUNTERS, PHASES, cachedCtxGroup, cachedContextKey, lastPlayers);
         }
         for (int i = 0; i < ProfPhases.COUNT; i++) {
            WINDOW_PHASE_NS[i] += PHASES.frameNs[i];
         }
         PHASES.endFrame();
         windowFrames++;
         windowVmaCreates += COUNTERS.vmaBufferCreates;
         windowWaitNs += COUNTERS.vkWaitSemaphoresNs;
         windowSubmitNs += COUNTERS.vkQueueSubmitNs;
         windowDraws += COUNTERS.totalDraws();
         if (windowFrameN == windowFrameNs.length) {
            windowFrameNs = Arrays.copyOf(windowFrameNs, windowFrameNs.length * 2);
         }
         windowFrameNs[windowFrameN++] = durationNs;
         AbHarness.addCore(WINDOW_CORE_NS, COUNTERS);
         windowPackets += COUNTERS.packetsHandled;
         windowUploadBytes += COUNTERS.stagingUploadBytes;
         for (int i = 0; i < ProfPassBucket.COUNT; i++) {
            windowPipelineBinds += COUNTERS.pipelineBinds[i];
            windowTextureBinds += COUNTERS.textureBinds[i];
         }

         if (now - windowStartNs >= 1_000_000_000L) {
            long f0 = System.nanoTime();
            flushWindowLine(now, allocNow);
            long fNs = System.nanoTime() - f0;
            selfFlushes++;
            selfFlushNs += fNs;
            if (fNs > selfFlushMaxNs) {
               selfFlushMaxNs = fNs;
            }
            lastFlushNs = fNs;
         }

         if (sessionEndTargetNs > 0L && now >= sessionEndTargetNs) {
            finishSession(null);
            return;
         }
      }

      prevFrameStartNs = now;
      frameIndex++;
      COUNTERS.resetFrame();
      // one ring slot per frame, rotated here on the render thread (never per encoder submit: see GpuTimestampRing)
      harvestGpu();
      GPU_RING.beginFrame(frameIndex);
      // lands in the next frame's duration (it runs after this frame's start stamp)
      long self = System.nanoTime() - now;
      selfFrames++;
      selfNs += self;
      windowSelfNs += self;
      if (self > selfMaxNs) {
         selfMaxNs = self;
      }
   }

   // encoder submits (any thread: Polydium submits on its PresentThread); gpuRing.submitsPerFrame
   private static final java.util.concurrent.atomic.LongAdder SUBMITS = new java.util.concurrent.atomic.LongAdder();
   private static long submitsAtStart;

   public static void onSubmit() {
      if (active) {
         SUBMITS.increment();
      }
   }

   private static void harvestGpu() {
      Arrays.fill(SCRATCH_GPU_BUCKETS, 0L);
      long gpuTotal = GPU_RING.rotateAndHarvest(SCRATCH_GPU_BUCKETS);
      if (gpuTotal >= 0L) {
         GPU_RING.noteHarvestResult(gpuTotal);
         RING.recordGpuHarvest(gpuTotal, SCRATCH_GPU_BUCKETS, cachedContextKey);
         if (AbHarness.running) {
            AbHarness.onGpu(gpuTotal, SCRATCH_GPU_BUCKETS);
         }
         windowGpuNs += gpuTotal;
         windowGpuFrames++;
         for (int i = 0; i < ProfPassBucket.COUNT; i++) {
            WINDOW_GPASS_NS[i] += SCRATCH_GPU_BUCKETS[i];
         }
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
            cachedCtxGroup = AbHarness.ctxGroup(screen, phase);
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


   // T02 step 1: where the once-per-second flush spends its render-thread time (the move off-thread is chosen from this)
   static final String[] FLUSH_PARTS = {"heapGc", "phases", "format", "gui", "settingsPoll", "threads", "extrasReset", "driver"};
   static final long[] FLUSH_PART_NS = new long[FLUSH_PARTS.length];
   static final long[] FLUSH_PART_MAX_NS = new long[FLUSH_PARTS.length];

   private static long flushPart(int part, long t0) {
      long t1 = System.nanoTime();
      long d = t1 - t0;
      FLUSH_PART_NS[part] += d;
      if (d > FLUSH_PART_MAX_NS[part]) {
         FLUSH_PART_MAX_NS[part] = d;
      }
      return t1;
   }

   static String flushPartsJson(long flushes) {
      StringBuilder sb = new StringBuilder(256).append('{');
      for (int i = 0; i < FLUSH_PARTS.length; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(FLUSH_PARTS[i]).append("\": {\"avgUs\": ")
            .append(String.format(Locale.ROOT, "%.1f", flushes > 0L ? FLUSH_PART_NS[i] / 1e3 / flushes : 0.0))
            .append(", \"maxUs\": ").append(String.format(Locale.ROOT, "%.1f", FLUSH_PART_MAX_NS[i] / 1e3)).append('}');
      }
      return sb.append('}').toString();
   }

   private static void flushWindowLine(long now, long allocNow) {
      long pt = System.nanoTime();
      long heap = usedHeapMb();
      if (heap > heapPeakMb) heapPeakMb = heap;
      long gcNow = totalGcMs();
      long gcDelta = Math.max(0L, gcNow - windowGcStartMs);
      double allocMb = Math.max(0L, allocNow - windowAllocStartBytes) / (1024.0 * 1024.0);
      double gpuAvgMs = windowGpuFrames > 0L ? (windowGpuNs / (double)windowGpuFrames) / 1_000_000.0 : -1.0;
      long tSec = (now - sessionStartNs) / 1_000_000_000L;
      pt = flushPart(0, pt);

      if (windowWinLines >= windowLineCap) {
         windowLinesDropped++;
      } else {
         windowWinLines++;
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
         pt = flushPart(1, pt);
         WINDOW_LINES.add(String.format(
            Locale.ROOT,
            "{\"type\":\"win\",\"t\":%d,\"frames\":%d,\"gpuAvgMs\":%.3f,\"allocMB\":%.1f,\"heapMB\":%d,\"gcMs\":%d,\"vmaCreates\":%d,\"draws\":%d,\"waitUs\":%.1f,\"submitUs\":%.1f,\"focused\":%s,\"drv\":%s,\"gtl\":%s,\"phaseMs\":%s,\"ctx\":\"%s\"%s%s}",
            tSec, windowFrames, gpuAvgMs, allocMb, heap, gcDelta, windowVmaCreates, windowDraws,
            windowFrames == 0 ? 0.0 : windowWaitNs / 1e3 / windowFrames, windowFrames == 0 ? 0.0 : windowSubmitNs / 1e3 / windowFrames,
            Minecraft.getInstance().isWindowActive(), driverWindowJson(), timelineWindowJson(), ph, escapeJson(cachedFullContext), ProfSections.windowFragments(),
            windowExtrasJson()
         ));
         pt = flushPart(2, pt);
         // per-second GUI cache counters ("gui")
         {
            String line = WINDOW_LINES.removeLast();
            String field;
            try { field = io.github.aeterna.gui.GuiWaveStats.windowJson(); } catch (Throwable t) { field = "{\"error\":\"" + escapeJson(t.toString()) + "\"}"; }
            WINDOW_LINES.add(line.substring(0, line.length() - 1) + ",\"gui\":" + field + "}");
         }
         pt = flushPart(3, pt);
      }
      Arrays.fill(WINDOW_PHASE_NS, 0L);
      ProfSettings.poll(tSec);
      pt = flushPart(4, pt);
      ProfThreads.sample(tSec);
      // thread lines are one per window too; they get their own share of the cap
      ProfThreads.drainTo(WINDOW_LINES, 2 * windowLineCap);
      pt = flushPart(5, pt);
      resetWindowExtras();
      pt = flushPart(6, pt);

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
      GpuTimeline.snapshot(GTL_WINDOW);
      flushPart(7, pt);
   }

   private static void resetWindowExtras() {
      windowFrameN = 0;
      windowSelfNs = 0L;
      Arrays.fill(WINDOW_CORE_NS, 0L);
      Arrays.fill(WINDOW_GPASS_NS, 0L);
      windowPackets = 0L;
      windowUploadBytes = 0L;
      windowPipelineBinds = 0L;
      windowTextureBinds = 0L;
      gcSplit(GC_SCRATCH, false);
      windowGcPauses0 = GC_SCRATCH[0];
      windowGcCycles0 = GC_SCRATCH[1];
      gcSplit(GC_SCRATCH, true);
      windowGcPauseMs0 = GC_SCRATCH[0];
      windowGcCycleMs0 = GC_SCRATCH[1];
   }

   // W1 window fields: frame-time spread, core phases, GPU per pass, packets/uploads/binds, entities, game context group, GC split
   private static String windowExtrasJson() {
      double[] st = ProfStats.windowStats(windowFrameNs, windowFrameN);
      long f = Math.max(1L, windowFrames);
      StringBuilder sb = new StringBuilder(768);
      sb.append(String.format(Locale.ROOT, ",\"p50Ms\":%.3f,\"p99Ms\":%.3f,\"maxMs\":%.3f,\"jitterMs\":%.3f,\"coreUs\":{", st[0] / 1e6, st[1] / 1e6, st[2] / 1e6,
         st[3] / 1e6));
      for (int i = 0; i < WINDOW_CORE_NS.length; i++) {
         if (i > 0) {
            sb.append(',');
         }
         sb.append('"').append(AbHarness.CORE_NAMES[i]).append("\":").append(String.format(Locale.ROOT, "%.1f", WINDOW_CORE_NS[i] / 1e3 / f));
      }
      sb.append("},\"gpuPassUs\":{");
      boolean first = true;
      for (int i = 0; i < ProfPassBucket.COUNT; i++) {
         if (windowGpuFrames == 0L || WINDOW_GPASS_NS[i] == 0L) {
            continue;
         }
         if (!first) {
            sb.append(',');
         }
         first = false;
         sb.append('"').append(ProfPassBucket.NAMES[i]).append("\":").append(String.format(Locale.ROOT, "%.1f", WINDOW_GPASS_NS[i] / 1e3 / windowGpuFrames));
      }
      int entities = -1;
      Minecraft mc = Minecraft.getInstance();
      if (mc.level != null) {
         entities = mc.level.getEntityCount();
      }
      gcSplit(GC_SCRATCH, false);
      long pauses = GC_SCRATCH[0] - windowGcPauses0;
      long cycles = GC_SCRATCH[1] - windowGcCycles0;
      gcSplit(GC_SCRATCH, true);
      sb.append(String.format(Locale.ROOT,
         "},\"packets\":%d,\"uploadKB\":%.1f,\"pipelineBinds\":%.1f,\"textureBinds\":%.1f,\"entities\":%d,\"ctxGroup\":\"%s\",\"gcPauses\":%d,\"gcPauseMs\":%d,\"gcCycles\":%d,\"gcCycleMs\":%d,\"profSelfUs\":%.2f,\"profPrevFlushUs\":%.1f",
         windowPackets, windowUploadBytes / 1024.0, windowPipelineBinds / (double)f, windowTextureBinds / (double)f, entities,
         AbHarness.CTX_NAMES[cachedCtxGroup], pauses, GC_SCRATCH[0] - windowGcPauseMs0, cycles, GC_SCRATCH[1] - windowGcCycleMs0,
         windowSelfNs / 1e3 / f, lastFlushNs / 1e3));
      return sb.toString();
   }

   // Per-second driver line ("drv"): built by DriverStats.windowJson, which keeps every older key and adds frames, presentPath,
   // Polydium worker / inline present and hand-off wait time (per-frame values divide by rendered frames, not presents).
   // submitUs above is exclusive of the frames-in-flight wait since 153aca86; drv.submitInclUs is the old (inclusive) number.
   private static String driverWindowJson() {
      DriverStats.snapshot(DRV_NOW);
      return DriverStats.windowJson(DRV_NOW, DRV_WINDOW);
   }

   // GpuTimeline (P1 probe) accumulators: session start, window start, now (render thread)
   private static final long[] GTL_SESSION = new long[GpuTimeline.ACC_LEN];
   private static final long[] GTL_WINDOW = new long[GpuTimeline.ACC_LEN];
   private static final long[] GTL_NOW = new long[GpuTimeline.ACC_LEN];

   private static String timelineWindowJson() {
      GpuTimeline.snapshot(GTL_NOW);
      return GpuTimeline.windowJson(GTL_NOW, GTL_WINDOW);
   }

   private static void finishSession(@Nullable FabricClientCommandSource source) {
      active = false;
      com.adm.events.core.SubscribeWhile.changed();
      // the summary reports the frame watch as it ran: written before it is stopped (audit 4)
      writeFiles(source, true);
      // after the summary read its accumulators; closes its query pool
      GpuTimeline.stop();
      if (frameWatchSession != 0) {
         io.github.aeterna.FrameWatch.stop(frameWatchSession);
         frameWatchSession = 0;
      }
      GPU_RING.close();
   }

   private static void snapshotStartCaches() {
      startHudRebuilds = RetainedHudCache.totalRebuilds();
      startHudReuses = RetainedHudCache.totalReuses();
      startVertexHits = VertexReplay.replayed;
      startVertexMisses = VertexReplay.built;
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
      NetLatency.resetSession();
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

      ProfThreads.drainTo(WINDOW_LINES, 2 * windowLineCap);
      String threadsName = "aeterna-prof-" + ts + ".threads.json";
      if (isStop) {
         ProfThreads.finish(FabricLoader.getInstance().getGameDir().resolve(threadsName), durationSec);
      }
      lastThreadsName = isStop ? threadsName : null;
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
      if (isStop) {
         AbHarness.finish(gameDir, ts, source);
      }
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
      sb.append("{\n  \"schemaVersion\": 3,\n");
      sb.append("  \"definitions\": {\"worstFrames.gc\": \"GC pauses (stop-the-world) that ended during the frame; schemaVersion <= 2 also counted concurrent collector cycles\", ")
         .append("\"worstFrames.gcCycles\": \"concurrent collector cycles that ended during the frame (the game kept running)\", ")
         .append("\"gcAndAlloc.gcCount/gcTotalMs\": \"every collector bean, pauses and cycles (unchanged since v2)\", ")
         .append("\"cpuPhasesAvgMs.guiRender\": \"GuiRenderer.render (GUI draw submission after the world); before 2026-12-10 never hooked, always 0\", ")
         .append("\"gpuPasses.SWAPCHAIN_BLIT\": \"GPU time of the final copy into the swapchain image; before 2026-12-10 never hooked\", ")
         .append("\"gpuRing\": \"per-pass GPU timestamps; before 2026-12-10 the ring rotated on every encoder submit (an extra submit per frame halved gpuAvg; under Polydium the harvest ran on its PresentThread), averaged partial frames as whole ones and lost passes past 32 uncounted. partialFrames are now left out of every GPU average; pairsDropped/truncatedFrames count passes past slotsPerFrame (Prof GPU Pass Slots)\", ")
         .append("\"netLatency.queueWait\": \"netty arrival of a server tick's ping -> the client-thread marker queued behind it (the frame-gated wait of that tick's packets; the queue drains once per frame); *AtMost = upper edge of the log2 bucket holding the quantile\", ")
         .append("\"netLatency.tickPhase\": \"client tick start - netty arrival of the newest server tick, once per server tick: the extra wait of what Minecraft applies only in a client tick; lateTicks = a whole tick or more\", ")
         .append("\"caches.guiItem.heads\": \"HeadProfiles: player-head skins as vanilla drew them (after every hook); captures = heads drawn inside a cache's resolution, notLoaded = of them still on the default skin (never kept), probes/uncaptured = hotbar pre-checks / ones whose skin read a mod hid\", ")
         .append("\"caches.guiItem.sharedEvictionsTotal\": \"GUI item states pushed out of the shared LRU (sharedMax: Tuning > GUI Item Cache Size, guessed): near 0 means its size and key granularity cost nothing\", ")
         .append("\"caches.guiItem.sharedPeak\": \"largest the shared LRU has been since launch: with 0 evictions, the working set to derive sharedMax from\", ")
         .append("\"frameTimesMs\": \"focused-window frames only (since 2026-12-11; earlier dumps mixed in unfocused frames, which vanilla caps at 60 fps on the pause screen); frameTimesMsAll = every frame; unfocusedFrames = the difference\", ")
         .append("\"windows\": \"type win: one line per second; type threads: every thread's CPU over that second (one window late)\"},\n");
      sb.append("  \"provenance\": ").append(provenanceJson()).append(",\n");
      sb.append(String.format(Locale.ROOT,
         "  \"meta\": {\"gpu\": \"%s\", \"driver\": \"%s\", \"durationSec\": %.3f, \"sessionStartEpochMs\": %d, \"totalFrames\": %d, \"gpuMeasuredFrames\": %d, \"droppedGpuFrames\": %d, \"mods\": {\"sodium\": %s, \"polydium\": %s, \"immediatelyfast\": %s, \"obe\": %s, \"moreculling\": %s}},\n",
         escapeJson(gpuName), escapeJson(driver), durationSec, sessionStartEpochMs, RING.totalFrames(), RING.gpuMeasuredFrames, GPU_RING.droppedFrames(),
         fl.isModLoaded("sodium"), fl.isModLoaded("polydium"), fl.isModLoaded("immediatelyfast"), fl.isModLoaded("obe"), fl.isModLoaded("moreculling")
      ));

      appendFrameTimes(sb, "frameTimesMs", RING.focused());
      appendFrameTimes(sb, "frameTimesMsAll", RING.all());
      sb.append("  \"unfocusedFrames\": ").append(RING.all().frames() - RING.focused().frames()).append(",\n");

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
      gcSplit(GC_SCRATCH, false);
      long pausesD = GC_SCRATCH[0] - startGcPauses;
      long cyclesD = GC_SCRATCH[1] - startGcCycles;
      gcSplit(GC_SCRATCH, true);
      StringBuilder beans = new StringBuilder("[");
      for (int i = 0; i < GC_BEANS.size(); i++) {
         if (i > 0) beans.append(", ");
         beans.append("{\"name\": \"").append(escapeJson(GC_BEANS.get(i).getName())).append("\", \"concurrent\": ").append(GC_CONCURRENT[i]).append('}');
      }
      beans.append(']');
      sb.append(String.format(Locale.ROOT,
         "  \"gcAndAlloc\": {\"renderThreadAllocMBps\": %.2f, \"heapStartMB\": %d, \"heapEndMB\": %d, \"heapPeakMB\": %d, \"gcCount\": %d, \"gcTotalMs\": %d, \"gcPauses\": %d, \"gcPauseMs\": %d, \"gcCycles\": %d, \"gcCycleMs\": %d, \"gcBeans\": %s, \"directMemMB\": %d},\n",
         (totalAllocBytes / (1024.0 * 1024.0)) / durationSec, heapStartMb, usedHeapMb(), heapPeakMb, gcCountDelta, gcMsDelta, pausesD,
         GC_SCRATCH[0] - startGcPauseMs, cyclesD, GC_SCRATCH[1] - startGcCycleMs, beans, directMemMb()
      ));

      sb.append(String.format(Locale.ROOT,
         "  \"caches\": {\"retainedHud\": {\"rebuilds\": %d, \"reuses\": %d, \"byLayer\": {\"hotbar\": %d, \"thirdParty\": %d, \"engStatic\": %d, \"engFast\": %d, \"staticPackets\": %d, \"engSlow\": %d}}, \"stateCache\": {\"hits\": %d, \"rebuilt\": %d}, \"vertexReplay\": {\"hits\": %d, \"misses\": %d}, \"submitReplay\": {\"hits\": %d, \"misses\": %d}, \"textLayout\": {\"hits\": %d, \"misses\": %d, \"widthMutations\": %d, \"widthEpochMisses\": %d}, \"nameTag\": {\"hits\": %d, \"misses\": %d}, \"guiItem\": {\"hits\": %d, \"misses\": %d, \"sharedEvictionsTotal\": %d, \"sharedSize\": %d, \"sharedPeak\": %d, \"sharedMax\": %d, \"headDeferredTotal\": %d, \"headWaitsTotal\": %d, \"heads\": %s}, \"guiText\": {\"hits\": %d, \"misses\": %d}, \"regionGpu\": {\"uploads\": %d, \"draws\": %d}, \"itemGpu\": {\"uploads\": %d, \"hits\": %d}, \"hologramGpu\": {\"uploads\": %d, \"draws\": %d}, \"gpuPool\": {\"liveBytes\": %d, \"liveBuffers\": %d, \"pooledBytes\": %d, \"pooledBuffers\": %d, \"hits\": %d, \"misses\": %d, \"pendingRetire\": %d}, \"spatialCull\": {\"entitiesSkipped\": %d, \"cellsCulled\": %d, \"hologramsSkipped\": %d}},\n",
         RetainedHudCache.totalRebuilds() - startHudRebuilds, RetainedHudCache.totalReuses() - startHudReuses,
         HUD_LAYER_REBUILDS[0], HUD_LAYER_REBUILDS[1], HUD_LAYER_REBUILDS[2], HUD_LAYER_REBUILDS[3], HUD_LAYER_REBUILDS[4], HUD_LAYER_REBUILDS[5],
         RenderStateCache.hits - startStateHits, RenderStateCache.rebuilt - startStateRebuilt,
         VertexReplay.replayed - startVertexHits, VertexReplay.built - startVertexMisses,
         SubmitReplay.replayed - startSubmitHits, SubmitReplay.built - startSubmitMisses,
         TextLayoutCache.hits - startLayoutHits, TextLayoutCache.misses - startLayoutMisses, TextLayoutCache.widthMutations, TextLayoutCache.widthEpochMisses,
         NameTagReplay.replayed - startNameTagHits, NameTagReplay.built - startNameTagMisses,
         GuiItemCache.hits - startGuiItemHits, GuiItemCache.misses - startGuiItemMisses, GuiItemCache.sharedEvictions, GuiItemCache.sharedSize(), GuiItemCache.sharedPeak, io.github.aeterna.Tunables.guiItemSharedMax,
         GuiItemCache.headDeferred, GuiItemCache.headWaits, io.github.aeterna.HeadProfiles.json(),
         GuiTextCache.hits - startGuiTextHits, GuiTextCache.misses - startGuiTextMisses,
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
      boolean fwActive = io.github.aeterna.FrameWatch.isActive();
      sb.append("  \"frameWatch\": {\"active\": ").append(fwActive).append(", \"ownedBySession\": ")
         .append(frameWatchSession != 0 && io.github.aeterna.FrameWatch.session() == frameWatchSession)
         .append(", \"file\": \"").append(fwActive ? io.github.aeterna.FrameWatch.currentFile : "").append("\"},\n");
      sb.append("  \"profNamesDropped\": ").append(droppedNames).append(",\n");
      sb.append("  \"driverSync\": ").append(DriverStats.toJson(DRV_NOW, DRV_SESSION)).append(",\n");
      GpuTimeline.snapshot(GTL_NOW);
      sb.append("  \"gpuTimeline\": ").append(GpuTimeline.toJson(GTL_NOW, GTL_SESSION)).append(",\n");
      sb.append("  \"entityStates\": ").append(io.github.aeterna.LiveStateStats.toJson(startLiveState)).append(",\n");
      sb.append("  \"hudScheduler\": ").append(RetainedHudCache.schedulerJson()).append(",\n");
      sb.append("  \"hudWave\": ").append(io.github.aeterna.gui.HudWaveStats.toJson()).append(",\n");
      // per-frame draw-list sorts and dynamic transform copies, both allocation-free now (R2): totals since launch
      sb.append("  \"gpuSorts\": ").append(io.github.aeterna.gpu.StableSort.json()).append(",\n");
      sb.append("  \"frameMatrixPool\": ").append(io.github.aeterna.gpu.FrameMatrixPool.json()).append(",\n");
      sb.append("  \"netLatency\": ").append(NetLatency.json()).append(",\n");
      long ringFrames = Math.max(1L, RING.totalFrames());
      sb.append(String.format(Locale.ROOT,
         "  \"gpuRing\": {\"rotation\": \"per frame, render thread\", \"slotsPerFrame\": %d, \"harvestedFrames\": %d, \"partialFrames\": %d, \"droppedFrames\": %d, \"pairsDropped\": %d, \"truncatedFrames\": %d, \"submitsPerFrame\": %.3f},\n",
         GPU_RING.maxPairs(), GPU_RING.harvestedFrames(), GPU_RING.partialFrames(), GPU_RING.droppedFrames(), GPU_RING.pairsDropped(),
         GPU_RING.truncatedFrames(), (SUBMITS.sum() - submitsAtStart) / (double)ringFrames));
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
         if ((phaseHooksSeen & (1L << i)) != 0) {
            if (!firstHook) sb.append(", ");
            sb.append('"').append(ProfPhases.NAMES[i]).append('"');
            firstHook = false;
         }
      }
      sb.append("],\n");
      sb.append("  \"windowLineCap\": ").append(windowLineCap).append(", \"windowLinesDropped\": ").append(windowLinesDropped).append(",\n");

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
      sb.append("  \"threadsFile\": ").append(lastThreadsName == null ? "null" : "\"" + lastThreadsName + "\"").append(",\n");
      sb.append(String.format(Locale.ROOT,
         "  \"profilerSelf\": {\"what\": \"render-thread time of the profiler's own per-frame bookkeeping (lands in the next frame's duration); phase hooks, GPU queries and JFR are not included\", \"frames\": %d, \"avgUsPerFrame\": %.3f, \"maxUs\": %.1f, \"windowFlushes\": %d, \"flushAvgUs\": %.1f, \"flushMaxUs\": %.1f, \"flushParts\": %s, \"windowFragmentUs\": %s},\n",
         selfFrames, selfFrames > 0L ? selfNs / 1e3 / selfFrames : 0.0, selfMaxNs / 1e3, selfFlushes, selfFlushes > 0L ? selfFlushNs / 1e3 / selfFlushes : 0.0,
         selfFlushMaxNs / 1e3, flushPartsJson(selfFlushes), ProfSections.windowTimingJson(selfFlushes)));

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

      ProfSections.appendSummaries(sb);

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
            + io.github.aeterna.ItemAppearanceCache.profilePending + ", \"appearanceStaleGeneration\": "
            + io.github.aeterna.ItemAppearanceCache.staleGeneration + ", \"itemRootsGeneration\": " + io.github.aeterna.ItemRoots.generation
            + ", \"hologramShouldRenderCalls\": " + io.github.aeterna.culling.SpatialVisibilityCache.hologramShouldRenderCalls
            + ", \"hologramPacketRechecks\": " + io.github.aeterna.culling.SpatialVisibilityCache.hologramPacketRechecks + "}";
      } catch (Throwable t) { rgJson = "{\"error\": \"" + escapeJson(t.toString()) + "\"}"; }
      sb.append("  \"replayGate\": ").append(rgJson).append(",\n");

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
            "\"%s\": {\"frames\": %d, \"avgMs\": %.3f, \"maxMs\": %.3f, \"ge2ms\": %d, \"gpuAvgMs\": %.3f, \"allocKBPerFrame\": %.2f, \"gcPauses\": %d}",
            escapeJson(e.getKey()), cs.frames, cs.frames > 0 ? (cs.totalNs / (double)cs.frames) / 1e6 : 0.0,
            cs.maxNs / 1e6, cs.ge2ms, cs.gpuFrames > 0 ? (cs.gpuTotalNs / (double)cs.gpuFrames) / 1e6 : -1.0,
            cs.frames > 0 ? cs.allocBytes / 1024.0 / cs.frames : 0.0, cs.gcPauses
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
            "    {\"frame\": %d, \"ms\": %.3f, \"tickMs\": %.3f, \"pollMs\": %.3f, \"extractMs\": %.3f, \"extractGuiMs\": %.3f, \"worldMs\": %.3f, \"hudMs\": %.3f, \"waitMs\": %.3f, \"acquireMs\": %.3f, \"blitMs\": %.3f, \"submitMs\": %.3f, \"presentMs\": %.3f, \"vkSubmits\": %d, \"semWaits\": %d, \"phasesMs\": %s, \"unaccountedMs\": %.3f, \"gc\": %d, \"gcCycles\": %d, \"vmaCreates\": %d, \"vma\": \"%s\", \"slowPacket\": \"%s\", \"slowTick\": \"%s\", \"draws\": %d, \"allocKB\": %d, \"phaseAllocKB\": %s, \"hudRebuilt\": \"%s\", \"events\": %s, \"ctx\": \"%s\"}%s\n",
            w.frameIndex(), w.durationNs() / 1e6, w.tickNs() / 1e6, w.pollEventsNs() / 1e6, w.extractWorldNs() / 1e6, w.extractGuiNs() / 1e6,
            w.worldSubmitNs() / 1e6, w.hudCaptureNs() / 1e6, w.presentWaitNs() / 1e6, w.acquireNs() / 1e6, w.presentBlitNs() / 1e6,
            w.vkSubmitNs() / 1e6, w.vkPresentNs() / 1e6, w.vkQueueSubmits(), w.vkSemWaits(), ph, unaccountedNs / 1e6, w.gcCount(), w.gcCycles(),
            w.vmaCreates(), escapeJson(w.vmaDetail()), escapeJson(w.slowPacket()), escapeJson(w.slowTick()), w.draws(), w.allocBytes() >> 10, pa, FrameWatch.formatHudMask(w.hudMask()), ev,
            escapeJson(w.context()), i + 1 < RING.worstFrames.size() ? "," : ""
         ));
      }
      sb.append("  ]\n}\n");
      return sb.toString();
   }

   // what produced this dump: mod versions, JVM, OS, every setting at the start and each change during the session
   private static String provenanceJson() {
      FabricLoader fl = FabricLoader.getInstance();
      StringBuilder sb = new StringBuilder(96 * 1024).append('{');
      List<String> mods = new ArrayList<>();
      for (var mod : fl.getAllMods()) {
         var md = mod.getMetadata();
         mods.add("\"" + escapeJson(md.getId()) + "\": \"" + escapeJson(md.getVersion().getFriendlyString()) + "\"");
      }
      java.util.Collections.sort(mods);
      sb.append("\"engineerclient\": \"").append(fl.getModContainer("engineerclient").map(c -> escapeJson(c.getMetadata().getVersion().getFriendlyString())).orElse("?"))
         .append("\", \"minecraft\": \"").append(fl.getModContainer("minecraft").map(c -> escapeJson(c.getMetadata().getVersion().getFriendlyString())).orElse("?"))
         .append("\", \"mods\": {").append(String.join(", ", mods)).append('}');
      List<String> args = new ArrayList<>();
      // dumps get shared: the home folder (Windows user name) becomes "~"
      String home = System.getProperty("user.home", "").replace("\\", "/");
      try {
         for (String a : ManagementFactory.getRuntimeMXBean().getInputArguments()) {
            String v = a.replace("\\", "/");
            if (home.length() > 3) {
               v = v.replace(home, "~");
            }
            args.add("\"" + escapeJson(v) + "\"");
         }
      } catch (Throwable ignored) {
      }
      sb.append(", \"jvm\": {\"version\": \"").append(escapeJson(System.getProperty("java.version", "?"))).append("\", \"vendor\": \"")
         .append(escapeJson(System.getProperty("java.vendor", "?"))).append("\", \"vm\": \"").append(escapeJson(System.getProperty("java.vm.name", "?")))
         .append("\", \"maxHeapMB\": ").append(Runtime.getRuntime().maxMemory() >> 20).append(", \"cores\": ").append(Runtime.getRuntime().availableProcessors())
         .append(", \"args\": [").append(String.join(", ", args)).append("]}");
      sb.append(", \"os\": {\"name\": \"").append(escapeJson(System.getProperty("os.name", "?"))).append("\", \"version\": \"")
         .append(escapeJson(System.getProperty("os.version", "?"))).append("\", \"arch\": \"").append(escapeJson(System.getProperty("os.arch", "?"))).append("\"}");
      sb.append(", \"jfr\": ").append(io.github.aeterna.Tunables.profJfr).append(", \"abRun\": ").append(sessionAbRun);
      sb.append(", \"settingsAtStart\": ").append(ProfSettings.startJson());
      sb.append(", \"settingsChanges\": ").append(ProfSettings.changesJson());
      return sb.append('}').toString();
   }

   // --- Profiler HUD (AeternaModule), render thread
   public static boolean isActive() {
      return active;
   }

   public static long hudSecond() {
      return hudSecond(System.nanoTime());
   }

   public static long hudSecond(long nowNs) {
      return active ? (nowNs - sessionStartNs) / 1_000_000_000L : 0L;
   }

   public static String hudLine() {
      return String.format(Locale.ROOT, "prof %ds | %d frames | %d windows (%d dropped)%s", hudSecond(), RING.totalFrames(), windowWinLines,
         windowLinesDropped, sessionAbRun ? " | A/B" : "");
   }

   private static double nsToAvgMs(long totalNs, long frames) {
      return (totalNs / (double)frames) / 1_000_000.0;
   }

   private static String escapeJson(String s) {
      if (s == null) return "";
      return s.replace("\\", "\\\\").replace("\"", "\\\"");
   }

   private static void appendFrameTimes(StringBuilder sb, String name, FrameRecordRing.Dist d) {
      long n = Math.max(1L, d.frames());
      sb.append(String.format(Locale.ROOT,
         "  \"%s\": {\"frames\": %d, \"avg\": %.3f, \"p50\": %.3f, \"p95\": %.3f, \"p99\": %.3f, \"p999\": %.3f, \"max\": %.3f, \"ge2ms\": %d, \"ge2msPct\": %.2f, \"ge5ms\": %d, \"ge10ms\": %d, \"ge16ms\": %d},\n",
         name, d.frames(), d.avgMs(), d.percentileMs(50.0), d.percentileMs(95.0), d.percentileMs(99.0), d.percentileMs(99.9), d.maxMs(),
         d.ge2msCount(), 100.0 * d.ge2msCount() / n, d.ge5msCount(), d.ge10msCount(), d.ge16msCount()));
   }
}
