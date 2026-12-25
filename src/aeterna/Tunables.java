package io.github.aeterna;

import java.util.Locale;

/**
 * Every guessed (not measured / not derived from vanilla or captures) number the engine uses, in one place.
 * DEF_* = the value the code shipped with before it was surfaced (pinned by CleanupWaveTest); the live field is written from
 * the settings (Render Engine > Tuning) on the client tick and read on the render thread (same game thread).
 * Each is also printed on its debug overlay and in /aeterna prof summaries ("tunables").
 */
public final class Tunables {
   private Tunables() {}

   // Hidden dev toggle (default off): gates verbose render-thread and backend engine INFO logs so normal players' latest.log stays clean.
   // Kept on Tunables (no FabricLoader <clinit> dependency) so headless JUnit tests can touch GPU/engine classes safely.
   public static volatile boolean devLogging = false;

   // --- EntityVisState: culling box padding around the tick-swept bounding box; bigger entities go to vanilla.
   public static final double DEF_VIS_PAD = 0.55;
   public static final double DEF_VIS_TOP_PAD_NAMED = 0.75;
   public static final float DEF_VIS_FALLBACK_WIDTH = 2.0F;
   public static final float DEF_VIS_FALLBACK_HEIGHT = 3.0F;
   public static double visPad = DEF_VIS_PAD;
   public static double visTopPadNamed = DEF_VIS_TOP_PAD_NAMED;
   public static float visFallbackWidth = DEF_VIS_FALLBACK_WIDTH;
   public static float visFallbackHeight = DEF_VIS_FALLBACK_HEIGHT;

   // --- SpatialVisibilityCache
   // Line-of-sight raycasts allowed on a non-tick frame (tick frames get 0: their results come from the tick).
   public static final int DEF_RAYCAST_BUDGET = 16;
   // Camera move (blocks, any axis) in one frame that counts as a teleport and forces fresh LOS.
   public static final double DEF_CAMERA_JUMP = 2.0;
   // Ticks after a world load during which Sodium's occlusion graph is not trusted (still meshing).
   public static final int DEF_LOAD_GRACE_TICKS = 20;
   // LOS reuse: occluded entity closer than this (blocks) is rechecked every tick / after a small move.
   public static final double DEF_LOS_NEAR_DIST = 24.0; // was 576 = 24^2
   public static final double DEF_LOS_STATIC_DISP = 0.25;
   public static final double DEF_LOS_NEAR_OCCLUDED_DISP = 0.5;
   public static final double DEF_LOS_FAR_OCCLUDED_DISP = 1.5;
   public static final double DEF_LOS_VISIBLE_DISP = 2.0;
   // Routine raycast may be deferred while the previous result is younger than this (ticks).
   public static final int DEF_LOS_DEFER_AGE = 4;
   // Entity + camera ~static: previous LOS reused up to this age (ticks).
   public static final int DEF_LOS_STATIC_MAX_AGE = 7;
   // GPU-retained rigid entity light / name recheck interval (ticks).
   public static final int DEF_RIGID_LIGHT_RECHECK = 5;
   public static int raycastBudget = DEF_RAYCAST_BUDGET;
   public static double cameraJump = DEF_CAMERA_JUMP;
   public static int loadGraceTicks = DEF_LOAD_GRACE_TICKS;
   public static double losNearDist = DEF_LOS_NEAR_DIST;
   public static double losStaticDisp = DEF_LOS_STATIC_DISP;
   public static double losNearOccludedDisp = DEF_LOS_NEAR_OCCLUDED_DISP;
   public static double losFarOccludedDisp = DEF_LOS_FAR_OCCLUDED_DISP;
   public static double losVisibleDisp = DEF_LOS_VISIBLE_DISP;
   public static int losDeferAge = DEF_LOS_DEFER_AGE;
   public static int losStaticMaxAge = DEF_LOS_STATIC_MAX_AGE;
   public static int rigidLightRecheck = DEF_RIGID_LIGHT_RECHECK;

   // (skull block light recheck interval removed: skull light is event-driven, BlockEntityFilter light index / LightSectionSwapMixin)

   // --- Retained world overlays (World Overlays > Tuning writes these on the client tick; read on the render thread).
   // Draws between shadow rebuilds of a key-driven layer (0 = off).
   public static final int DEF_OVERLAY_SHADOW_FRAMES = 30;
   // First this many draws of each overlay owner are timed + logged ([Overlay][ColdStart]).
   public static final int DEF_OVERLAY_COLD_DRAWS = 20;
   // Frames in a row with queued-but-never-drawn layers before the GPU path turns itself off (0 = never).
   public static final int DEF_OVERLAY_AUTO_OFF_FRAMES = 3;
   // Rebuild/upload/fallback log lines per owner per second (and tripwire lines per kind per second).
   public static final int DEF_OVERLAY_LOG_PER_SECOND = 20;
   // A layer whose content changed on this many consecutive draws is per-frame content: drawn on the old path (no per-frame
   // re-upload) until it holds still for one draw. 0 = never (always re-upload). Guessed: 3 = a change on every frame for longer
   // than a one-off rebuild plus one settle frame.
   public static final int DEF_OVERLAY_VOLATILE_STREAK = 3;
   public static int overlayShadowFrames = DEF_OVERLAY_SHADOW_FRAMES;
   public static int overlayColdDraws = DEF_OVERLAY_COLD_DRAWS;
   public static int overlayAutoOffFrames = DEF_OVERLAY_AUTO_OFF_FRAMES;
   public static int overlayLogPerSecond = DEF_OVERLAY_LOG_PER_SECOND;
   public static int overlayVolatileStreak = DEF_OVERLAY_VOLATILE_STREAK;
   // Devgineer jar: overlay debug checks (shadow verify, cold-start timing, per-rebuild/upload logs) default on there only.
   public static final boolean DEVGINEER = present("com.devgineerclient.DevgineerClient");
   public static boolean overlayDebug = DEVGINEER;

   private static boolean present(String name) {
      try {
         Class.forName(name, false, Tunables.class.getClassLoader());
         return true;
      } catch (Throwable t) {
         return false;
      }
   }

   public static String describeOverlays() {
      return String.format(Locale.ROOT, "shadow %df cold %d autoOff %df log %d/s volatile %df",
         overlayShadowFrames, overlayColdDraws, overlayAutoOffFrames, overlayLogPerSecond, overlayVolatileStreak);
   }

   public static String overlaysJson() {
      return String.format(Locale.ROOT, "{\"overlayShadowFrames\": %d, \"overlayColdDraws\": %d, \"overlayAutoOffFrames\": %d, \"overlayLogPerSecond\": %d, \"overlayVolatileStreak\": %d}",
         overlayShadowFrames, overlayColdDraws, overlayAutoOffFrames, overlayLogPerSecond, overlayVolatileStreak);
   }

   // --- Mob Smoothness (MobInterpolation, Server Rate mode): rule applied to the measured packet-gap histograms
   // (MobPacketIntervals). A gap length counts as a cadence of the type when it carries at least this share of the packets a
   // vanilla glide could cover; types with fewer samples stay vanilla. Guessed thresholds over measured data.
   public static final double DEF_MOB_INTERVAL_MIN_SHARE = 0.10;
   public static final int DEF_MOB_INTERVAL_MIN_SAMPLES = 200;
   public static final double DEF_MOB_INTERP_EPSILON = 0.05;
   public static double mobIntervalMinShare = DEF_MOB_INTERVAL_MIN_SHARE;
   public static int mobIntervalMinSamples = DEF_MOB_INTERVAL_MIN_SAMPLES;
   public static double mobInterpEpsilon = DEF_MOB_INTERP_EPSILON;

   public static String describeMobSmoothness() {
      return String.format(Locale.ROOT, "minShare %.2f minSamples %d eps %.2fb", mobIntervalMinShare, mobIntervalMinSamples, mobInterpEpsilon);
   }

   // --- Replay gate (RenderStateCache): an entity's recorded submit / vertices are replayed only on frames whose freshly extracted
   // state equals the previous frame's field for field. Replay shadow: every N frames a replayed entity is also submitted the
   // vanilla way and the two submit lists compared (mismatch = a state field the key misses).
   // Retained skull region cells (GpuRegionBatchManager): a changed cell is rebuilt within these per-frame budgets; over budget it
   // keeps drawing its old geometry (a removed or retextured skull lingers) - counted as staleCellDraws in the prof
   // blockEntityFilter.cellBudget section. Guessed: both pre-date measurement.
   // Debug HUD text (SnapshotLines): rebuilt every N gui ticks on the HUD pass, never in stateHash. Debug = the 1 Hz HUDs (GUI Engine,
   // HUD Engine, Driver Sync, Mob Smoothness, Item Name Tags, Entity Engine, Overlay Engine, Terrain Draw), stats = the 2 Hz ones
   // (Entity States, Culling, Chunk Build, Hook, Tick).
   // Guessed: the cadences the HUDs already had.
   public static final int DEF_HUD_DEBUG_SNAPSHOT_TICKS = 20;
   public static final int DEF_HUD_STATS_SNAPSHOT_TICKS = 10;
   public static int hudDebugSnapshotTicks = DEF_HUD_DEBUG_SNAPSHOT_TICKS;
   public static int hudStatsSnapshotTicks = DEF_HUD_STATS_SNAPSHOT_TICKS;

   public static final int DEF_SKULL_CELL_BUILDS_PER_FRAME = 4;
   public static final int DEF_SKULL_CELL_UPLOAD_KB_PER_FRAME = 1024;
   public static int skullCellBuildsPerFrame = DEF_SKULL_CELL_BUILDS_PER_FRAME;
   public static int skullCellUploadKbPerFrame = DEF_SKULL_CELL_UPLOAD_KB_PER_FRAME;

   public static final int DEF_REPLAY_SHADOW_EVERY_FRAMES = 30;
   public static int replayShadowEveryFrames = DEF_REPLAY_SHADOW_EVERY_FRAMES;
   // Replay routing (ReplayRoute): a class's gate / submit / prepare costs are timed on 1 of this many frames (nothing timed on the
   // others); each cost is smoothed over this many timed frames; a class routed to vanilla is gated again for this many frames (the
   // first ReplayRoute.WARMUP untimed) every this many frames. Measurement rate vs reaction time: not derived.
   public static final int DEF_REPLAY_ROUTE_SAMPLE_EVERY = 64;
   public static final int DEF_REPLAY_ROUTE_WINDOW = 16;
   public static final int DEF_REPLAY_ROUTE_PROBE_FRAMES = 8;
   public static final int DEF_REPLAY_ROUTE_PROBE_EVERY = 1024;
   public static int replayRouteSampleEvery = DEF_REPLAY_ROUTE_SAMPLE_EVERY;
   public static int replayRouteWindow = DEF_REPLAY_ROUTE_WINDOW;
   public static int replayRouteProbeFrames = DEF_REPLAY_ROUTE_PROBE_FRAMES;
   public static int replayRouteProbeEvery = DEF_REPLAY_ROUTE_PROBE_EVERY;

   // --- RetainedHudCache: with more than this many active layers one composite blit is drawn instead of per-layer blits.
   public static final int DEF_HUD_DIRECT_BLIT_MAX_LAYERS = 2;
   public static int hudDirectBlitMaxLayers = DEF_HUD_DIRECT_BLIT_MAX_LAYERS;
   // Content changes per second at which a retained layer leaves the composite and is blitted directly. 3 = first integer
   // above the Engineer slow tier's 2.5 Hz ceiling (20 ticks / hudSlowCadenceTicks); not measured.
   public static final int DEF_HUD_COMPOSITE_CHURN_LIMIT = 3;
   public static int hudCompositeChurnLimit = DEF_HUD_COMPOSITE_CHURN_LIMIT;
   // Tile edge (screen pixels) of the retained-layer blit occupancy mask (GuiTileMask); converted to GUI units per GUI scale.
   // 32 = guessed: small enough to skip the gaps between scattered widgets, big enough to keep the rect count low. Not measured.
   public static final int DEF_HUD_BLIT_TILE_PX = 32;
   public static int hudBlitTilePx = DEF_HUD_BLIT_TILE_PX;
   // --- HudDefaultLayout (D53): the GUI size module HUD defaults were laid out in. Inferred, not measured: every default fits
   // 960x540 (GUI scale 2 at 1080p; the largest, Current Section, sits at 900,520). Gap between stacked default HUDs: guessed.
   public static final int DEF_HUD_DESIGN_W = 960;
   public static final int DEF_HUD_DESIGN_H = 540;
   public static final int DEF_HUD_DEFAULT_GAP = 2;
   public static int hudDesignW = DEF_HUD_DESIGN_W;
   public static int hudDesignH = DEF_HUD_DESIGN_H;
   public static int hudDefaultGap = DEF_HUD_DEFAULT_GAP;

   // --- TextLayoutCache: idle slot TTL, TTL under pressure, slot count that counts as pressure.
   public static final long DEF_TEXT_IDLE_TTL_MS = 5_000L;
   public static final long DEF_TEXT_PRESSURE_TTL_MS = 500L;
   public static final int DEF_TEXT_MAX_SLOTS = 8192;
   public static long textIdleTtlNs = DEF_TEXT_IDLE_TTL_MS * 1_000_000L;
   public static long textPressureTtlNs = DEF_TEXT_PRESSURE_TTL_MS * 1_000_000L;
   public static int textMaxSlots = DEF_TEXT_MAX_SLOTS;

   // GuiItemCache's shared LRU (distinct item looks drawn in GUIs/HUDs). Never filled in any dump: sizes 302 (Hub) / 59 (dungeon) /
   // 11 (A/B), 0 evictions. caches.guiItem.sharedPeak gives the real working set to derive it from; until then the old value.
   public static final int DEF_GUI_ITEM_SHARED_MAX = 512;
   public static int guiItemSharedMax = DEF_GUI_ITEM_SHARED_MAX;

   // --- RetainedHudCache: an Engineer layer capture (extract + flush) slower than this logs [HUD][SLOW_REBUILD]. 4 ms = a quarter
   // of a 60 Hz frame; not measured.
   public static final double DEF_HUD_SLOW_REBUILD_MS = 4.0;
   public static long hudSlowRebuildNs = (long)(DEF_HUD_SLOW_REBUILD_MS * 1_000_000.0);
   // A layer outside the composite (churn >= hudCompositeChurnLimit) rejoins it once its churn falls to this many changes a
   // second or fewer (hysteresis: a layer near the limit no longer flips every window). 1 = guessed; not measured.
   public static final int DEF_HUD_COMPOSITE_CHURN_REJOIN = 1;
   public static int hudCompositeChurnRejoin = DEF_HUD_COMPOSITE_CHURN_REJOIN;
   // EngineerHudCache.countWhile token period while a split counts (owner rule: splits redraw at 60 fps while counting).
   public static final long DEF_HUD_COUNT_FRAME_NS = 1_000_000_000L / 60;
   public static long hudCountFrameNs = DEF_HUD_COUNT_FRAME_NS;
   // HUD Engine > Uncapped Timers: a counting timer's token moves every frame instead of every hudCountFrameNs
   public static volatile boolean hudCountUncapped = false;
   // Engineer widget tiers: changes this many ticks apart or closer count as a moving widget (out of the static target); a
   // moving widget changing faster than every hudSlowCadenceTicks ticks goes to the fast target. 40 / 8 = the shipped values,
   // guessed (8 = 2.5 Hz: 2 Hz clocks/stats stay slow); not measured.
   public static final int DEF_HUD_VOLATILE_WINDOW_TICKS = 40;
   public static int hudVolatileWindowTicks = DEF_HUD_VOLATILE_WINDOW_TICKS;
   public static final int DEF_HUD_SLOW_CADENCE_TICKS = 8;
   public static int hudSlowCadenceTicks = DEF_HUD_SLOW_CADENCE_TICKS;

   // --- Camera zoom ease (ZoomEase): exponential time constant, frame gap above which the zoom snaps to its target instead
   // of easing (a hitch/pause), and the factor difference treated as converged. Feel values the zoom shipped with; not measured.
   public static final double DEF_ZOOM_EASE_TIME_CONST_S = 0.06;
   public static final double DEF_ZOOM_SNAP_GAP_S = 0.5;
   public static final double DEF_ZOOM_CONVERGE_EPS = 1e-3;
   public static double zoomEaseTimeConstS = DEF_ZOOM_EASE_TIME_CONST_S;
   public static double zoomSnapGapS = DEF_ZOOM_SNAP_GAP_S;
   public static double zoomConvergeEps = DEF_ZOOM_CONVERGE_EPS;
   // Scroll zoom: factor per wheel step in (out = 1 / step; was the literal pair 1.25 / 0.8) and the most the wheel can zoom
   // (x the zoom factor). Not measured.
   public static final double DEF_ZOOM_SCROLL_STEP = 1.25;
   public static final double DEF_ZOOM_SCROLL_MAX = 50.0;
   public static double zoomScrollStep = DEF_ZOOM_SCROLL_STEP;
   public static double zoomScrollMax = DEF_ZOOM_SCROLL_MAX;

   // --- Hook/Tick Engine, guessed. HookGuard: first N errors per site logged with a stack trace, then one line per interval.
   public static final int DEF_HOOK_ERROR_STACK_TRACES = 3;
   public static final long DEF_HOOK_ERROR_LOG_INTERVAL_MS = 10_000L;
   public static volatile int hookErrorStackTraces = DEF_HOOK_ERROR_STACK_TRACES;
   public static volatile long hookErrorLogIntervalMs = DEF_HOOK_ERROR_LOG_INTERVAL_MS;
   // ADR shadow verify: each clean entity re-checked once every N ticks (1 = every tick).
   public static final int DEF_ADR_SHADOW_SAMPLE_EVERY = 16;
   public static volatile int adrShadowSampleEvery = DEF_ADR_SHADOW_SAMPLE_EVERY;
   // POV Previews: rooms prebuilt only while the piece pools are under this fraction of their cap (was 7 / 10).
   public static final double DEF_POV_PREBUILD_POOL_FRACTION = 0.7;
   public static volatile double povPrebuildPoolFraction = DEF_POV_PREBUILD_POOL_FRACTION;
   // High Priority Network Thread: netty thread priority (was 8).
   public static final int DEF_NETTY_THREAD_PRIORITY = 8;
   public static volatile int nettyThreadPriority = DEF_NETTY_THREAD_PRIORITY;
   // chat components mutated in place: first N logged.
   public static final int DEF_CHAT_MUTATION_LOG_LINES = 20;
   public static volatile int chatMutationLogLines = DEF_CHAT_MUTATION_LOG_LINES;

   public static String describeTickHookWave2() {
      return String.format(Locale.ROOT, "hookErr stack %d then 1/%ds | adrShadow 1/%dt | povPrebuild <%.0f%% | netty prio %d | chatMut log %d",
         hookErrorStackTraces, hookErrorLogIntervalMs / 1000L, adrShadowSampleEvery, povPrebuildPoolFraction * 100.0, nettyThreadPriority, chatMutationLogLines);
   }

   public static String tickHookWave2Json() {
      return String.format(Locale.ROOT,
         "{\"hookErrorStackTraces\": %d, \"hookErrorLogIntervalMs\": %d, \"adrShadowSampleEvery\": %d, \"povPrebuildPoolFraction\": %.3f, "
            + "\"nettyThreadPriority\": %d, \"chatMutationLogLines\": %d}",
         hookErrorStackTraces, hookErrorLogIntervalMs, adrShadowSampleEvery, povPrebuildPoolFraction, nettyThreadPriority, chatMutationLogLines);
   }

   // --- POV Previews piece pools (PiecePool): pool size (vertices; 2^21 x 16 B CompactMesh vertices = 32 MB),
   // pool count cap (memory cap = pools x size), idle time before a piece's space is freed (relaxed / when every pool is full),
   // how often idle pieces are swept, decodes in flight, decode worker threads, room-adjacency map cap. Not measured.
   public static final int DEF_POV_POOL_VERTICES = 1 << 21;
   public static final int DEF_POV_MAX_POOLS = 8;
   public static final long DEF_POV_IDLE_MS = 60_000L;
   public static final long DEF_POV_CROWDED_IDLE_MS = 2_000L;
   public static final long DEF_POV_IDLE_SWEEP_MS = 1_000L;
   public static final int DEF_POV_DECODES_IN_FLIGHT = 64;
   public static final int DEF_POV_DECODE_WORKERS = 2;
   public static final int DEF_POV_ROOM_ADJACENCY_CAP = 2048;
   public static int povPoolVertices = DEF_POV_POOL_VERTICES;
   public static int povMaxPools = DEF_POV_MAX_POOLS;
   public static long povIdleMs = DEF_POV_IDLE_MS;
   public static long povCrowdedIdleMs = DEF_POV_CROWDED_IDLE_MS;
   public static long povIdleSweepMs = DEF_POV_IDLE_SWEEP_MS;
   public static int povDecodesInFlight = DEF_POV_DECODES_IN_FLIGHT;
   public static int povDecodeWorkers = DEF_POV_DECODE_WORKERS;
   public static int povRoomAdjacencyCap = DEF_POV_ROOM_ADJACENCY_CAP;

   // --- AeternaProfiler: distinct HUD widget names / VMA labels kept per session (the rest are counted as dropped).
   public static final int DEF_PROF_NAME_CAP = 128;
   public static int profNameCap = DEF_PROF_NAME_CAP;

   // --- /aeterna prof auto (AbHarness). Guessed, not measured:
   // block length (each block runs one random on/off assignment of every factor);
   // settle: frames this soon after a switch are not counted (must exceed one client tick, 50 ms, so every module's tick sync
   // has pushed the new value, plus cache refill after a flip);
   // default run length when the command gives none, and the longest run accepted;
   // slow hold: slow toggles (AbFactors.SLOW: cache rebuilds, visibility graphs) are redrawn only this often; also the segment
   // length that clusters the robust standard errors;
   // slow settle: after a slow toggle actually changes, frames are not counted until this has passed (must cover Chunk
   // Culling's once-a-second settings sync, 1000 ms, plus the rebuild it triggers).
   public static final int DEF_AB_BLOCK_MS = 500;
   public static final int DEF_AB_SETTLE_MS = 150;
   public static final int DEF_AB_SECONDS = 300;
   public static final int DEF_AB_MAX_SECONDS = 900;
   public static final int DEF_AB_SLOW_HOLD_MS = 5000;
   public static final int DEF_AB_SLOW_SETTLE_MS = 1500;
   public static int abBlockMs = DEF_AB_BLOCK_MS;
   public static int abSettleMs = DEF_AB_SETTLE_MS;
   public static int abSeconds = DEF_AB_SECONDS;
   public static int abMaxSeconds = DEF_AB_MAX_SECONDS;
   public static int abSlowHoldMs = DEF_AB_SLOW_HOLD_MS;
   public static int abSlowSettleMs = DEF_AB_SLOW_SETTLE_MS;
   // screening (/aeterna prof auto screen): a round-1 group whose pooled frameUs |t| reaches this is split into its toggles in
   // round 2. Guessed: 3 is ab_report's flag line (~0.3% false-positive chance per group at large dof).
   public static final double DEF_AB_SCREEN_T = 3.0;
   public static double abScreenT = DEF_AB_SCREEN_T;
   // length of a screening round and of the entity run. Guessed: PERF_PLAN_1211 section 5 sized it for SE ~6 us (cp49 DC noise).
   public static final int DEF_AB_SCREEN_SECONDS = 600;
   public static int abScreenSeconds = DEF_AB_SCREEN_SECONDS;

   // --- /aeterna prof JFR side-recording (ProfJfr). Guessed, not measured:
   // on/off (off = no .jfr, for the lightest possible FPS baseline);
   // native: sampling period of threads inside native code (Vulkan driver, SDL); JFR's own "profile" preset uses 20 ms;
   // safepoint: safepoints shorter than this are not recorded;
   // thread stats: period of the per-thread allocation totals (who besides the render thread feeds the GC).
   public static final boolean DEF_PROF_JFR = true;
   public static final int DEF_PROF_JFR_NATIVE_MS = 20;
   public static final int DEF_PROF_JFR_SAFEPOINT_MS = 1;
   public static final int DEF_PROF_JFR_THREAD_STATS_MS = 1000;
   public static boolean profJfr = DEF_PROF_JFR;
   public static int profJfrNativeMs = DEF_PROF_JFR_NATIVE_MS;
   public static int profJfrSafepointMs = DEF_PROF_JFR_SAFEPOINT_MS;
   public static int profJfrThreadStatsMs = DEF_PROF_JFR_THREAD_STATS_MS;
   // JFR sampling knobs of a /aeterna prof session (guessed starting points; ProfJfr snapshots them when a session starts and
   // writes that snapshot into the jfr summary "config"):
   // execution: Java CPU sample period per thread; alloc: ObjectAllocationSample throttle, samples per second;
   // lock / park / compile / vm op: the shortest monitor wait, thread park, JIT compile and VM operation that is recorded;
   // top: entries kept in each ranked list of the summary; stack depth: app frames (after the JDK's) that name a call site.
   public static final int DEF_PROF_JFR_EXECUTION_MS = 1;
   public static final int DEF_PROF_JFR_ALLOC_PER_SEC = 3000;
   public static final int DEF_PROF_JFR_LOCK_MS = 1;
   public static final int DEF_PROF_JFR_PARK_MS = 2;
   public static final int DEF_PROF_JFR_COMPILE_MS = 20;
   public static final int DEF_PROF_JFR_VM_OP_MS = 1;
   public static final int DEF_PROF_JFR_TOP = 40;
   public static final int DEF_PROF_JFR_STACK_DEPTH = 3;
   // GPU pass timestamp pairs recorded per frame (each pass's start/end). Passes past it are counted (gpuRing.pairsDropped), not
   // timed. Guessed: raise it when pairsDropped is not 0. Read at /aeterna prof start (the query pool is sized from it).
   public static final int DEF_PROF_GPU_MAX_PAIRS = 32;
   public static int profGpuMaxPairs = DEF_PROF_GPU_MAX_PAIRS;
   // GPU timeline probe (GpuTimeline, P1): recalibrate GPU<->CPU clocks this often (they drift a few ppm), and use a QPC rate only
   // once measured over at least this long (rate error = bracket / baseline). Guessed: gpuTimeline.calibration shows the result.
   public static final int DEF_PROF_TIMELINE_CAL_MS = 1000;
   public static final int DEF_PROF_TIMELINE_BASELINE_MS = 1000;
   public static int profTimelineCalMs = DEF_PROF_TIMELINE_CAL_MS;
   public static int profTimelineBaselineMs = DEF_PROF_TIMELINE_BASELINE_MS;
   public static int profJfrExecutionMs = DEF_PROF_JFR_EXECUTION_MS;
   public static int profJfrAllocPerSec = DEF_PROF_JFR_ALLOC_PER_SEC;
   public static int profJfrLockMs = DEF_PROF_JFR_LOCK_MS;
   public static int profJfrParkMs = DEF_PROF_JFR_PARK_MS;
   public static int profJfrCompileMs = DEF_PROF_JFR_COMPILE_MS;
   public static int profJfrVmOpMs = DEF_PROF_JFR_VM_OP_MS;
   public static int profJfrTop = DEF_PROF_JFR_TOP;
   public static int profJfrStackDepth = DEF_PROF_JFR_STACK_DEPTH;

   // --- Frame watch (spike stack sampler; N18: also runs during every non-A/B prof session). Guessed, not measured:
   // start sampling a frame once it is this old; a frame at least this long is "slow" (stacks + phases written); sampler poll period.
   public static final int DEF_FW_LOOK_AFTER_US = 1000;
   public static final int DEF_FW_SLOW_US = 2000;
   public static final int DEF_FW_POLL_US = 250;
   public static volatile int fwLookAfterUs = DEF_FW_LOOK_AFTER_US;
   public static volatile int fwSlowUs = DEF_FW_SLOW_US;
   public static volatile int fwPollUs = DEF_FW_POLL_US;
   // frames the render thread can finish before the sampler drains them (guessed: 16,384 = ~6.5 s at 2,500 fps; rounded down to
   // a power of two, read when a session starts; overflow is written to the frames file)
   public static final int DEF_FW_FRAME_RING = 16384;
   public static volatile int fwFrameRing = DEF_FW_FRAME_RING;
   // non-A/B prof sessions start (and stop) the frame watch if it is not already running
   public static volatile boolean profFrameWatch = true;

   // Ghost Mobs dwell (GhostMobs.kt rule 3): chosen from the 2,516-run sweep (scratchpad/dormant/ruleeval.txt), not derived:
   // 10 blocks / 100 ticks flagged 12 mobs with 0 false positives; 10/40 -> 46 (3 false), 10/20 -> 171 (8), 16/100 -> 41 (1).
   public static final double DEF_GHOST_DWELL_BLOCKS = 10.0;
   public static final int DEF_GHOST_DWELL_TICKS = 100;
   public static volatile double ghostDwellBlocks = DEF_GHOST_DWELL_BLOCKS;
   public static volatile int ghostDwellTicks = DEF_GHOST_DWELL_TICKS;

   public static String describeGhostMobs() {
      return String.format(Locale.ROOT, "ghost dwell %.0f blocks %dt", ghostDwellBlocks, ghostDwellTicks);
   }

   public static String describeFrameWatch() {
      return String.format(Locale.ROOT, "frame watch look %dus slow %dus poll %dus ring %d", fwLookAfterUs, fwSlowUs, fwPollUs, fwFrameRing);
   }

   public static String describeProf() {
      return String.format(Locale.ROOT, "jfr %s native %dms safepoint>=%dms threadStats %dms | gpu pass slots %d", profJfr ? "on" : "OFF", profJfrNativeMs,
         profJfrSafepointMs, profJfrThreadStatsMs, profGpuMaxPairs);
   }

   public static String describeProfSampling() {
      return String.format(Locale.ROOT, "jfr cpu %dms alloc %d/s lock>=%dms park>=%dms compile>=%dms vmop>=%dms top %d depth %d | gpu tl cal %dms base %dms",
         profJfrExecutionMs, profJfrAllocPerSec, profJfrLockMs, profJfrParkMs, profJfrCompileMs, profJfrVmOpMs, profJfrTop, profJfrStackDepth,
         profTimelineCalMs, profTimelineBaselineMs);
   }

   public static String describeAb() {
      return String.format(Locale.ROOT, "block %dms settle %dms slow hold %dms settle %dms run %ds max %ds screen %ds |t|>=%.1f", abBlockMs, abSettleMs, abSlowHoldMs,
         abSlowSettleMs, abSeconds, abMaxSeconds, abScreenSeconds, abScreenT);
   }

   // --- Terrain Draw (multi-draw-indirect terrain, project K). Guessed, not measured:
   // first size of the per-frame ring (region pages + indirect commands; a dungeon frame needs ~3 passes x (16 KiB page + ~4 KB));
   // growth factor when a frame needs more; frames between shadow verifications; structured log lines per second.
   public static final int DEF_TERRAIN_MDI_RING_INITIAL_KB = 256;
   public static final double DEF_TERRAIN_MDI_RING_GROW_FACTOR = 2.0;
   // shadow verification is a debug check: off by default (was 30)
   public static final int DEF_TERRAIN_SHADOW_EVERY_FRAMES = 0;
   public static final int DEF_TERRAIN_LOG_LINES_PER_SECOND = 20;
   public static int terrainMdiRingInitialKb = DEF_TERRAIN_MDI_RING_INITIAL_KB;
   public static double terrainMdiRingGrowFactor = DEF_TERRAIN_MDI_RING_GROW_FACTOR;
   // --- Terrain Draw audit P3 (GPU timestamps around each terrain layer draw). Guessed, not measured: timestamp pairs per frame
   // (3 layers, + one per extra OIT translucent stage; overflow counted as gpuOverflow). The 4-frame slot ring is not a guess: it
   // mirrors GpuTimestampRing (> MAX_SUBMITS_IN_FLIGHT = 2, so a slot's queries are finished before it is reset).
   public static final int DEF_TERRAIN_GPU_TIMER_PAIRS = 16;
   public static int terrainGpuTimerPairs = DEF_TERRAIN_GPU_TIMER_PAIRS;

   // --- NameTagVisibility (Instant Hide nametag / body line-of-sight rays). Old literals, none measured.
   // Closer than this (blocks, camera to tag) the tag is always visible (was MIN_CULL_DIST_SQ = 9 = 3^2).
   public static final double DEF_NAMETAG_MIN_CULL_DIST = 3.0;
   // Partial-occlusion edge rays: half the tag width (blocks) left/right of the centre ray.
   public static final double DEF_NAMETAG_HALF_WIDTH = 0.6;
   // Ray target above the bounding box top (blocks). Vanilla draws the tag at attachment+0.5, so this is a guess, not the tag centre.
   public static final double DEF_NAMETAG_LIFT = 0.3;
   // Voxel DDA steps per ray before it counts as clear.
   public static final int DEF_NAMETAG_MAX_STEPS = 128;
   // Body rays: head height, shoulder half-width and chest height as fractions of the bounding box.
   public static final double DEF_BODY_HEAD_FRAC = 0.9;
   public static final double DEF_BODY_HALF_WIDTH_FRAC = 0.45;
   public static final double DEF_BODY_CHEST_FRAC = 0.65;
   public static double nametagMinCullDist = DEF_NAMETAG_MIN_CULL_DIST;
   public static double nametagHalfWidth = DEF_NAMETAG_HALF_WIDTH;
   public static double nametagLift = DEF_NAMETAG_LIFT;
   public static int nametagMaxSteps = DEF_NAMETAG_MAX_STEPS;
   public static double bodyHeadFrac = DEF_BODY_HEAD_FRAC;
   public static double bodyHalfWidthFrac = DEF_BODY_HALF_WIDTH_FRAC;
   public static double bodyChestFrac = DEF_BODY_CHEST_FRAC;

   // --- Name tags / items (Item & Name Tag Engine).
   // Legacy name tag GPU path only: a READY entry waits this long before its mesh is uploaded (the retained engine has no wait).
   public static final long DEF_NAMETAG_GPU_SETTLE_MS = 250L;
   public static long nametagGpuSettleNs = DEF_NAMETAG_GPU_SETTLE_MS * 1_000_000L;
   // Moving hologram residency: name / flag recheck interval (ticks). The light is looked up when the block changes instead.
   public static final int DEF_HOLOGRAM_RECHECK_TICKS = 5;
   public static int hologramRecheckTicks = DEF_HOLOGRAM_RECHECK_TICKS;
   // Legacy item GPU path only: dropped/held items under this many vertices stayed on the CPU (the retained engine has no floor).
   public static final int DEF_ITEM_LEGACY_MIN_VERTICES = 96;
   public static int itemLegacyMinVertices = DEF_ITEM_LEGACY_MIN_VERTICES;
   // Item mesh / quad-list caches: LRU entry caps (was 512 meshes, quad lists cleared wholesale at 1024). The mesh cap bounds the
   // retained item engine's meshes when it is on and the legacy path's meshes when it is off (only one of them fills).
   public static final int DEF_ITEM_MESH_CAP = 512;
   public static final int DEF_ITEM_QUAD_LIST_CAP = 1024;
   public static int itemMeshCap = DEF_ITEM_MESH_CAP;
   public static int itemQuadListCap = DEF_ITEM_QUAD_LIST_CAP;

   // --- Project J (Entity Engine). Guessed, surfaced on the Entity Engine HUD + Entity Engine > Tuning + prof "entityInstancing".
   // Late ModelPart meshes kept (baked on first draw, not at model construction; one per part x vertex format): LRU above this.
   public static final int DEF_ENTITY_PART_MESH_CAP = 4096;
   // Pose-only refresh shadow: every N frames each gated live entity re-checks the skipped appearance steps the full way.
   public static final int DEF_POSE_SHADOW_EVERY_FRAMES = 30;
   // LiveStateStats allocation probe (JNI ThreadMXBean) taken on 1 of N live refreshes, scaled up (was every refresh: N = 1).
   public static final int DEF_LIVE_ALLOC_SAMPLE_EVERY = 64;
   public static int entityPartMeshCap = DEF_ENTITY_PART_MESH_CAP;
   public static int poseShadowEveryFrames = DEF_POSE_SHADOW_EVERY_FRAMES;
   public static int liveAllocSampleEvery = DEF_LIVE_ALLOC_SAMPLE_EVERY;

   // --- Chunk Build Engine (late-latch, exact permits, idle pre-mesh lane). Guessed; in prof "chunkBuild.config.tunables".
   // A chunk-build wait still blocked after this long logs [CHUNKBUILD][PERMIT_STALL] and keeps waiting (log slice only, never
   // changes when anything shows).
   public static final long DEF_CHUNK_BUILD_STALL_LOG_MS = 1000L;
   public static long chunkBuildStallLogMs = DEF_CHUNK_BUILD_STALL_LOG_MS;
   // Pre-mesh jobs waiting in the idle lane at most (this x Sodium's builder threads): bounds how stale a queued job's block
   // snapshot gets and how much section-copy memory waits.
   public static final int DEF_PREMESH_IDLE_DEPTH_PER_THREAD = 1;
   public static int premeshIdleDepthPerThread = DEF_PREMESH_IDLE_DEPTH_PER_THREAD;

   public static String chunkBuildJson() {
      return String.format(Locale.ROOT, "{\"chunkBuildStallLogMs\": %d, \"premeshIdleDepthPerThread\": %d}", chunkBuildStallLogMs, premeshIdleDepthPerThread);
   }

   public static String describeEntityEngine() {
      return String.format(Locale.ROOT, "partMeshCap %d poseShadow 1/%df allocSample 1/%d",
         entityPartMeshCap, poseShadowEveryFrames, liveAllocSampleEvery);
   }

   public static String entityEngineJson() {
      return String.format(Locale.ROOT,
         "{\"entityPartMeshCap\": %d, \"poseShadowEveryFrames\": %d, \"liveAllocSampleEvery\": %d}",
         entityPartMeshCap, poseShadowEveryFrames, liveAllocSampleEvery);
   }

   public static String describeNameTagsItems() {
      return String.format(Locale.ROOT,
         "los near %.1f half %.2f lift %.2f steps %d body %.2f/%.2f/%.2f | settle %dms holo %dt | item floor %d mesh %d quads %d",
         nametagMinCullDist, nametagHalfWidth, nametagLift, nametagMaxSteps, bodyHeadFrac, bodyHalfWidthFrac, bodyChestFrac,
         nametagGpuSettleNs / 1_000_000L, hologramRecheckTicks, itemLegacyMinVertices, itemMeshCap, itemQuadListCap);
   }

   public static String nameTagsItemsJson() {
      return String.format(Locale.ROOT,
         "{\"nametagMinCullDist\": %.3f, \"nametagHalfWidth\": %.3f, \"nametagLift\": %.3f, \"nametagMaxSteps\": %d, \"bodyHeadFrac\": %.3f, "
            + "\"bodyHalfWidthFrac\": %.3f, \"bodyChestFrac\": %.3f, \"nametagGpuSettleMs\": %d, \"hologramRecheckTicks\": %d, "
            + "\"itemLegacyMinVertices\": %d, \"itemMeshCap\": %d, \"itemQuadListCap\": %d}",
         nametagMinCullDist, nametagHalfWidth, nametagLift, nametagMaxSteps, bodyHeadFrac, bodyHalfWidthFrac, bodyChestFrac,
         nametagGpuSettleNs / 1_000_000L, hologramRecheckTicks, itemLegacyMinVertices, itemMeshCap, itemQuadListCap);
   }

   public static String describeVisibility() {
      return String.format(Locale.ROOT,
         "pad %.2f top %.2f fb %.1fx%.1f | rays %d jump %.1f grace %dt | los near %.0f disp %.2f/%.2f/%.2f/%.2f age %d/%d | rigidLight %dt | replayShadow 1/%df | skullCells %d/f %dKB/f",
         visPad, visTopPadNamed, visFallbackWidth, visFallbackHeight, raycastBudget, cameraJump, loadGraceTicks,
         losNearDist, losStaticDisp, losNearOccludedDisp, losFarOccludedDisp, losVisibleDisp, losDeferAge, losStaticMaxAge,
         rigidLightRecheck, replayShadowEveryFrames, skullCellBuildsPerFrame, skullCellUploadKbPerFrame);
   }

   public static String describeHud() {
      return String.format(Locale.ROOT, "directBlit<=%d layers churn>=%d/s rejoin<=%d/s slow>%.1fms count %s tiers %dt/%dt blit tile %dpx | text ttl %dms/%dms cap %d | prof names %d | debug text %dt/%dt | gui items %d/%d pk %d | hud defaults %dx%d gap %d",
         hudDirectBlitMaxLayers, hudCompositeChurnLimit, hudCompositeChurnRejoin, hudSlowRebuildNs / 1e6, hudCountUncapped ? "uncapped" : String.format(Locale.ROOT, "%.1fms", hudCountFrameNs / 1e6), hudVolatileWindowTicks,
         hudSlowCadenceTicks, hudBlitTilePx,
         textIdleTtlNs / 1_000_000L, textPressureTtlNs / 1_000_000L, textMaxSlots, profNameCap, hudDebugSnapshotTicks, hudStatsSnapshotTicks,
         io.github.aeterna.gui.GuiItemCache.sharedSize(), guiItemSharedMax, io.github.aeterna.gui.GuiItemCache.sharedPeak,
         hudDesignW, hudDesignH, hudDefaultGap);
   }

   // Hook Engine HUD: zoom ease + POV piece pool numbers
   public static String describeHooks() {
      return String.format(Locale.ROOT, "zoom tau %.3fs snap>%.2fs eps %.0e scroll x%.2f max %.0f | pov pools %dx%dKv idle %ds/%ds sweep %dms inflight %d workers %d adj %d",
         zoomEaseTimeConstS, zoomSnapGapS, zoomConvergeEps, zoomScrollStep, zoomScrollMax, povMaxPools, povPoolVertices >> 10, povIdleMs / 1000L, povCrowdedIdleMs / 1000L,
         povIdleSweepMs, povDecodesInFlight, povDecodeWorkers, povRoomAdjacencyCap);
   }

   public static String toJson() {
      return String.format(Locale.ROOT,
         "{\"visPad\": %.3f, \"visTopPadNamed\": %.3f, \"visFallbackWidth\": %.2f, \"visFallbackHeight\": %.2f, \"raycastBudget\": %d, \"cameraJump\": %.2f, "
            + "\"loadGraceTicks\": %d, \"losNearDist\": %.1f, \"losStaticDisp\": %.3f, \"losNearOccludedDisp\": %.3f, \"losFarOccludedDisp\": %.3f, "
            + "\"losVisibleDisp\": %.3f, \"losDeferAge\": %d, \"losStaticMaxAge\": %d, \"rigidLightRecheck\": %d, "
            + "\"replayShadowEveryFrames\": %d, \"mobIntervalMinShare\": %.3f, \"mobIntervalMinSamples\": %d, \"mobInterpEpsilon\": %.3f, \"hudDirectBlitMaxLayers\": %d, \"hudCompositeChurnLimit\": %d, \"hudBlitTilePx\": %d, \"hudDesignW\": %d, \"hudDesignH\": %d, \"hudDefaultGap\": %d, "
            + "\"textIdleTtlMs\": %d, \"textPressureTtlMs\": %d, \"textMaxSlots\": %d, \"profNameCap\": %d, "
            + "\"hudSlowRebuildMs\": %.3f, \"hudCompositeChurnRejoin\": %d, \"hudCountFrameMs\": %.3f, \"hudVolatileWindowTicks\": %d, \"hudSlowCadenceTicks\": %d, "
            + "\"zoomEaseTimeConstS\": %.4f, \"zoomSnapGapS\": %.3f, \"zoomConvergeEps\": %.6f, \"zoomScrollStep\": %.3f, \"zoomScrollMax\": %.1f, "
            + "\"povPoolVertices\": %d, \"povMaxPools\": %d, \"povIdleMs\": %d, \"povCrowdedIdleMs\": %d, \"povIdleSweepMs\": %d, "
            + "\"povDecodesInFlight\": %d, \"povDecodeWorkers\": %d, \"povRoomAdjacencyCap\": %d, "
            + "\"abBlockMs\": %d, \"abSettleMs\": %d, \"abSeconds\": %d, \"abMaxSeconds\": %d, \"abSlowHoldMs\": %d, \"abSlowSettleMs\": %d, \"abScreenT\": %.2f, \"abScreenSeconds\": %d, "
            + "\"profJfr\": %s, \"profJfrNativeMs\": %d, \"profJfrSafepointMs\": %d, \"profJfrThreadStatsMs\": %d, "
            + "\"profJfrExecutionMs\": %d, \"profJfrAllocPerSec\": %d, \"profJfrLockMs\": %d, \"profJfrParkMs\": %d, \"profJfrCompileMs\": %d, "
            + "\"profJfrVmOpMs\": %d, \"profJfrTop\": %d, \"profJfrStackDepth\": %d, \"profGpuMaxPairs\": %d, \"profTimelineCalMs\": %d, \"profTimelineBaselineMs\": %d, "
            + "\"skullCellBuildsPerFrame\": %d, \"skullCellUploadKbPerFrame\": %d, \"hudDebugSnapshotTicks\": %d, \"hudStatsSnapshotTicks\": %d, \"guiItemSharedMax\": %d, \"serverBlockCapPerFrame\": %d, "
            + "\"fwLookAfterUs\": %d, \"fwSlowUs\": %d, \"fwPollUs\": %d, \"fwFrameRing\": %d}",
         visPad, visTopPadNamed, visFallbackWidth, visFallbackHeight, raycastBudget, cameraJump, loadGraceTicks, losNearDist,
         losStaticDisp, losNearOccludedDisp, losFarOccludedDisp, losVisibleDisp, losDeferAge, losStaticMaxAge, rigidLightRecheck,
         replayShadowEveryFrames, mobIntervalMinShare, mobIntervalMinSamples, mobInterpEpsilon, hudDirectBlitMaxLayers, hudCompositeChurnLimit, hudBlitTilePx, hudDesignW, hudDesignH, hudDefaultGap,
         textIdleTtlNs / 1_000_000L, textPressureTtlNs / 1_000_000L, textMaxSlots, profNameCap,
         hudSlowRebuildNs / 1e6, hudCompositeChurnRejoin, hudCountFrameNs / 1e6, hudVolatileWindowTicks, hudSlowCadenceTicks, zoomEaseTimeConstS, zoomSnapGapS, zoomConvergeEps, zoomScrollStep, zoomScrollMax,
         povPoolVertices, povMaxPools, povIdleMs, povCrowdedIdleMs, povIdleSweepMs, povDecodesInFlight, povDecodeWorkers, povRoomAdjacencyCap,
         abBlockMs, abSettleMs, abSeconds, abMaxSeconds, abSlowHoldMs, abSlowSettleMs, abScreenT, abScreenSeconds, profJfr, profJfrNativeMs, profJfrSafepointMs, profJfrThreadStatsMs,
         profJfrExecutionMs, profJfrAllocPerSec, profJfrLockMs, profJfrParkMs, profJfrCompileMs, profJfrVmOpMs, profJfrTop, profJfrStackDepth,
         profGpuMaxPairs, profTimelineCalMs, profTimelineBaselineMs, skullCellBuildsPerFrame, skullCellUploadKbPerFrame, hudDebugSnapshotTicks, hudStatsSnapshotTicks, guiItemSharedMax, serverBlockCapPerFrame,
         fwLookAfterUs, fwSlowUs, fwPollUs, fwFrameRing);
   }

   // Behind-Wall Mob Rays (opt-in): margin (blocks) around the drawn box on every side but down, for held items and swinging
   // limbs outside the box. Guessed: vanilla gives no per-model pose bound.
   public static final double DEF_WALL_RAY_MARGIN = 1.0;
   // Behind-Wall Mob Rays: entities whose rays may run per frame (up to 9 rays each). Past it an entity counts as visible.
   public static final int DEF_WALL_RAY_ENTITY_BUDGET = 64;
   // [VIS] shadow-mismatch log lines per world (all are counted).
   public static final int DEF_VIS_LOG_BUDGET = 50;
   // Instant Block Updates: non-blocking server-verified section rebuild cap per frame (prevents huge /fill spikes).
   public static final int DEF_SERVER_BLOCK_CAP_PER_FRAME = 64;
   public static double wallRayMargin = DEF_WALL_RAY_MARGIN;
   public static int wallRayEntityBudget = DEF_WALL_RAY_ENTITY_BUDGET;
   public static int visLogBudget = DEF_VIS_LOG_BUDGET;
   public static int serverBlockCapPerFrame = DEF_SERVER_BLOCK_CAP_PER_FRAME;
}
