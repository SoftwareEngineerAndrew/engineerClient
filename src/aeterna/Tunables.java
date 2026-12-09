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

   // --- Skull block retention: light recheck interval (ticks).
   public static final int DEF_SKULL_LIGHT_RECHECK = 10;
   public static int skullLightRecheck = DEF_SKULL_LIGHT_RECHECK;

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

   public static String describeOverlays() {
      return String.format(Locale.ROOT, "shadow %df cold %d autoOff %df log %d/s volatile %df",
         overlayShadowFrames, overlayColdDraws, overlayAutoOffFrames, overlayLogPerSecond, overlayVolatileStreak);
   }

   public static String overlaysJson() {
      return String.format(Locale.ROOT, "{\"overlayShadowFrames\": %d, \"overlayColdDraws\": %d, \"overlayAutoOffFrames\": %d, \"overlayLogPerSecond\": %d, \"overlayVolatileStreak\": %d}",
         overlayShadowFrames, overlayColdDraws, overlayAutoOffFrames, overlayLogPerSecond, overlayVolatileStreak);
   }

   // --- RenderStateCache: slow-path check spread (ticks, staggered by entity id) and entry expiry (+ spread).
   public static final int DEF_STATE_SLOW_CHECK_SPREAD = 5;
   public static final int DEF_STATE_EXPIRY_TICKS = 1200;
   public static final int DEF_STATE_EXPIRY_SPREAD = 200;
   public static int stateSlowCheckSpread = DEF_STATE_SLOW_CHECK_SPREAD;
   public static int stateExpiryTicks = DEF_STATE_EXPIRY_TICKS;
   public static int stateExpirySpread = DEF_STATE_EXPIRY_SPREAD;

   // --- RetainedHudCache: with more than this many active layers one composite blit is drawn instead of per-layer blits.
   public static final int DEF_HUD_DIRECT_BLIT_MAX_LAYERS = 2;
   public static int hudDirectBlitMaxLayers = DEF_HUD_DIRECT_BLIT_MAX_LAYERS;
   // Content changes per second at which a retained layer leaves the composite and is blitted directly. 3 = first integer
   // above the Engineer slow tier's 2.5 Hz ceiling (20 ticks / EngineerHudCache.SLOW_CADENCE_TICKS); not measured.
   public static final int DEF_HUD_COMPOSITE_CHURN_LIMIT = 3;
   public static int hudCompositeChurnLimit = DEF_HUD_COMPOSITE_CHURN_LIMIT;

   // --- TextLayoutCache: idle slot TTL, TTL under pressure, slot count that counts as pressure.
   public static final long DEF_TEXT_IDLE_TTL_MS = 5_000L;
   public static final long DEF_TEXT_PRESSURE_TTL_MS = 500L;
   public static final int DEF_TEXT_MAX_SLOTS = 8192;
   public static long textIdleTtlNs = DEF_TEXT_IDLE_TTL_MS * 1_000_000L;
   public static long textPressureTtlNs = DEF_TEXT_PRESSURE_TTL_MS * 1_000_000L;
   public static int textMaxSlots = DEF_TEXT_MAX_SLOTS;

   // --- AeternaProfiler: distinct HUD widget names / VMA labels kept per session (the rest are counted as dropped).
   public static final int DEF_PROF_NAME_CAP = 128;
   public static int profNameCap = DEF_PROF_NAME_CAP;

   public static String describeVisibility() {
      return String.format(Locale.ROOT,
         "pad %.2f top %.2f fb %.1fx%.1f | rays %d jump %.1f grace %dt | los near %.0f disp %.2f/%.2f/%.2f/%.2f age %d/%d | rigidLight %dt skullLight %dt | state spread %d exp %d+%d",
         visPad, visTopPadNamed, visFallbackWidth, visFallbackHeight, raycastBudget, cameraJump, loadGraceTicks,
         losNearDist, losStaticDisp, losNearOccludedDisp, losFarOccludedDisp, losVisibleDisp, losDeferAge, losStaticMaxAge,
         rigidLightRecheck, skullLightRecheck, stateSlowCheckSpread, stateExpiryTicks, stateExpirySpread);
   }

   public static String describeHud() {
      return String.format(Locale.ROOT, "directBlit<=%d layers churn>=%d/s | text ttl %dms/%dms cap %d | prof names %d",
         hudDirectBlitMaxLayers, hudCompositeChurnLimit, textIdleTtlNs / 1_000_000L, textPressureTtlNs / 1_000_000L, textMaxSlots, profNameCap);
   }

   public static String toJson() {
      return String.format(Locale.ROOT,
         "{\"visPad\": %.3f, \"visTopPadNamed\": %.3f, \"visFallbackWidth\": %.2f, \"visFallbackHeight\": %.2f, \"raycastBudget\": %d, \"cameraJump\": %.2f, "
            + "\"loadGraceTicks\": %d, \"losNearDist\": %.1f, \"losStaticDisp\": %.3f, \"losNearOccludedDisp\": %.3f, \"losFarOccludedDisp\": %.3f, "
            + "\"losVisibleDisp\": %.3f, \"losDeferAge\": %d, \"losStaticMaxAge\": %d, \"rigidLightRecheck\": %d, \"skullLightRecheck\": %d, "
            + "\"stateSlowCheckSpread\": %d, \"stateExpiryTicks\": %d, \"stateExpirySpread\": %d, \"hudDirectBlitMaxLayers\": %d, \"hudCompositeChurnLimit\": %d, "
            + "\"textIdleTtlMs\": %d, \"textPressureTtlMs\": %d, \"textMaxSlots\": %d, \"profNameCap\": %d}",
         visPad, visTopPadNamed, visFallbackWidth, visFallbackHeight, raycastBudget, cameraJump, loadGraceTicks, losNearDist,
         losStaticDisp, losNearOccludedDisp, losFarOccludedDisp, losVisibleDisp, losDeferAge, losStaticMaxAge, rigidLightRecheck,
         skullLightRecheck, stateSlowCheckSpread, stateExpiryTicks, stateExpirySpread, hudDirectBlitMaxLayers, hudCompositeChurnLimit,
         textIdleTtlNs / 1_000_000L, textPressureTtlNs / 1_000_000L, textMaxSlots, profNameCap);
   }
}
