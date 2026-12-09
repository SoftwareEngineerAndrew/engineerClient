package io.github.aeterna.gui;

import java.util.Locale;

// HUD wave C: A/B toggles (synced from Render Engine > HUD Engine settings) + counters for the HUD debug line and the
// "hudWave" object in /aeterna prof summaries. Render-thread counters, plain longs; packet-thread writers use the volatile
// version counters in HudVersions instead.
public final class HudWaveStats {
   // ---- A/B toggles (all true = new architecture; false = previous behaviour) ----
   public static boolean eventOverlays = true;
   public static boolean hotbarVersioning = true;
   public static boolean skipIdleThirdParty = true;
   public static boolean tabLayer = true;
   public static boolean slotPlan = true;
   public static boolean tooltipCache = true;
   public static boolean atlasBatch = true;
   public static boolean atlasPresize = true;
   public static boolean warmPoolPeak = true;
   public static boolean zeroAllocFrame = true;
   public static boolean cameraOverlayPlan = true;
   public static boolean bakeCrosshair = true;
   public static boolean effectsTickBlink = true;
   public static boolean vignetteTickCache = true;
   // capture content hash: unchanged / empty->empty captures skip the GPU flush and the composite
   public static boolean contentHash = true;
   // layers whose content changes >= Tunables.hudCompositeChurnLimit times a second are blitted directly, outside the composite
   public static boolean splitChurnLayers = true;
   // third-party elements attached to roots drawn inside the hotbar/static captures are probed per tick (key term)
   public static boolean attachedProbe = true;
   // retained HUD targets without a depth buffer unless a captured element's pipeline wants one
   public static boolean noDepthTargets = true;
   // destroy retained HUD targets + capture renderer while HUD Caching / the engine is off (persistent bypass)
   public static boolean freeTargetsWhenOff = true;
   // third-party layer captured per frame while a mid-tick probe sees its content move between ticks (ThirdPartyCadence);
   // off = once per HUD tick (old 20 Hz cadence)
   public static boolean adaptiveThirdParty = true;

   // ---- counters ----
   public static final int OVERLAY_DIRTY_MARKS = 0;
   public static final int OVERLAY_RECOMPUTES = 1;
   public static final int REBUILD_HOTBAR = 2;
   public static final int REBUILD_THIRD_PARTY = 3;
   public static final int REBUILD_ENG_STATIC = 4;
   public static final int REBUILD_ENG_SLOW = 5;
   public static final int REBUILD_ENG_FAST = 6;
   public static final int REBUILD_STATIC = 7;
   public static final int REBUILD_COMPOSITE = 8;
   public static final int THIRD_PARTY_SKIPS = 9;
   public static final int TAB_REBUILDS = 10;
   public static final int TAB_FRAMES = 11;
   public static final int TAB_SKIN_CHANGES = 12;
   public static final int SLOT_PLAN_REBUILDS = 13;
   public static final int SLOT_ENTRY_RECOMPUTES = 14;
   public static final int SLOT_PLANNED_DRAWS = 15;
   public static final int SLOT_COMPAT_POSTS = 16;
   public static final int TOOLTIP_HITS = 17;
   public static final int TOOLTIP_MISSES = 18;
   public static final int TOOLTIP_ANIMATED = 19;
   public static final int ATLAS_BATCHED_ITEMS = 20;
   public static final int ATLAS_BATCH_PASSES = 21;
   public static final int ATLAS_DIRECT_DRAWS = 22;
   public static final int ATLAS_PRESIZED = 23;
   public static final int STRATA_SKIPPED = 24;
   public static final int BLIT_STATE_REBUILDS = 25;
   public static final int BLIT_STATE_REUSES = 26;
   public static final int POV_HIDE_TRANSITIONS = 27;
   public static final int POV_HIDDEN_FRAMES = 28;
   public static final int CAMERA_FAST_FRAMES = 29;
   public static final int CAMERA_FULL_FRAMES = 30;
   public static final int CROSSHAIR_BAKED_FRAMES = 31;
   public static final int CROSSHAIR_LIVE_FRAMES = 32;
   public static final int HOTBAR_IDENTICAL_RESENDS = 33;
   public static final int HOTBAR_VERSION_SEEN = 34;
   public static final int TAB_VERSION_SEEN = 35;
   public static final int HOTBAR_UNVERSIONED = 36;
   public static final int TAB_HEART_BLINK_TICKS = 37;
   public static final int VIGNETTE_REPLAYS = 38;
   public static final int VIGNETTE_RECOMPUTES = 39;
   public static final int VIGNETTE_SUPPRESSED = 40;
   public static final int CONTENT_COMPARED = 41;
   public static final int CONTENT_UNCHANGED = 42;
   public static final int CONTENT_EMPTY_SKIPS = 43;
   public static final int CONTENT_CHANGED = 44;
   public static final int CONTENT_VOLATILE = 45;
   public static final int COMPOSITE_SKIPS = 46;
   public static final int COMPOSITE_SPLIT_FRAMES = 47;
   public static final int ATTACH_PROBES = 48;
   public static final int ATTACH_PROBE_ELEMENTS = 49;
   public static final int DEPTH_TARGET_FLUSHES = 50;
   public static final int TARGETS_FREED = 51;
   public static final int TARGET_ALLOCS = 52;
   // Engineer layer captures slower than Tunables.hudSlowRebuildNs ([HUD][SLOW_REBUILD])
   public static final int SLOW_REBUILDS = 53;
   public static final int COUNT = 54;
   public static final String[] NAMES = {
      "overlayDirtyMarks", "overlayRecomputes", "rebuildHotbar", "rebuildThirdParty", "rebuildEngStatic", "rebuildEngSlow", "rebuildEngFast",
      "rebuildStaticPackets", "rebuildComposite", "thirdPartySkips", "tabRebuilds", "tabFrames", "tabSkinChanges", "slotPlanRebuilds",
      "slotEntryRecomputes", "slotPlannedDraws", "slotCompatPosts", "tooltipHits", "tooltipMisses", "tooltipAnimated", "atlasBatchedItems",
      "atlasBatchPasses", "atlasDirectDraws", "atlasPresized", "strataSkipped", "blitStateRebuilds", "blitStateReuses", "povHideTransitions",
      "povHiddenFrames", "cameraFastFrames", "cameraFullFrames", "crosshairBakedFrames", "crosshairLiveFrames", "hotbarIdenticalResends",
      "hotbarVersionSeen", "tabVersionSeen", "hotbarUnversionedChanges", "tabHeartBlinkTicks", "vignetteReplays", "vignetteRecomputes",
      "vignetteSuppressed",
      "contentCompared", "contentUnchanged",
      "contentEmptySkips", "contentChanged", "contentVolatile", "compositeSkips", "compositeSplitFrames", "attachProbes", "attachProbeElements",
      "depthTargetFlushes", "targetsFreed", "targetAllocs", "slowRebuilds"
   };
   public static final long[] C = new long[COUNT];

   // Hotbar layer fingerprint terms: on every hotbar capture, each term that differs from the last capture is counted,
   // so the remaining rebuild causes are attributed (prof "hotbarTerms").
   public static final int HT_MODE = 0;
   public static final int HT_HEARTS = 1;
   public static final int HT_HEART_ANIM = 2;
   public static final int HT_ARMOR = 3;
   public static final int HT_FOOD = 4;
   public static final int HT_FOOD_JITTER = 5;
   public static final int HT_AIR = 6;
   public static final int HT_XP = 7;
   public static final int HT_VEHICLE = 8;
   public static final int HT_SELECTED = 9;
   public static final int HT_HIGHLIGHT = 10;
   public static final int HT_ITEMS = 11;
   public static final int HT_ITEMS_IN_PLACE = 12;
   public static final int HT_COOLDOWN = 13;
   public static final int HT_ATTACK = 14;
   public static final int HT_CROSSHAIR = 15;
   public static final int HT_POV_HIDE = 16;
   public static final int HT_ATTACHED = 17;
   public static final int HT_COUNT = 18;
   public static final String[] HT_NAMES = {
      "mode", "hearts", "heartAnim", "armor", "food", "foodJitter", "air", "xp", "vehicle", "selected", "highlight", "items", "itemsInPlace",
      "cooldown", "attack", "crosshair", "povHide", "attached"
   };
   public static final long[] HOTBAR_TERM_CHANGES = new long[HT_COUNT];
   // layer captured with no previous content (first build / invalidation), attributed separately
   public static long hotbarFirstBuilds;

   public static final int ST_SCOREBOARD = 0;
   public static final int ST_SETTINGS = 1;
   public static final int ST_ACTIONBAR = 2;
   public static final int ST_TITLE = 3;
   public static final int ST_EFFECTS = 4;
   public static final int ST_EFFECTS_BLINK = 5;
   public static final int ST_CHAT = 6;
   public static final int ST_CHAT_FADE = 7;
   public static final int ST_CHAT_SCREEN = 8;
   public static final int ST_BOSS = 9;
   public static final int ST_POV_HIDE = 10;
   public static final int ST_ATTACHED = 11;
   public static final int ST_COUNT = 12;
   public static final String[] ST_NAMES = {
      "scoreboard", "settings", "actionbar", "title", "effects", "effectsBlink", "chat", "chatFade", "chatScreen", "boss", "povHide", "attached"
   };
   public static final long[] STATIC_TERM_CHANGES = new long[ST_COUNT];
   public static long staticFirstBuilds;

   // ---- session (prof) baselines ----
   private static final long[] START = new long[COUNT];
   private static final long[] START_HT = new long[HT_COUNT];
   private static final long[] START_ST = new long[ST_COUNT];
   private static long startHotbarFirst;
   private static long startStaticFirst;

   // ---- 1 s window for the debug overlay ----
   private static final long[] WIN_PREV = new long[COUNT];
   public static final long[] WIN_RATE = new long[COUNT];
   private static final long[] WIN_PREV_HT = new long[HT_COUNT];
   public static final long[] WIN_RATE_HT = new long[HT_COUNT];
   private static long winAtNs;

   private HudWaveStats() {
   }

   public static void inc(int counter) {
      C[counter]++;
   }

   public static void add(int counter, long n) {
      C[counter] += n;
   }

   // Compares the term hashes of a fresh capture against the terms baked into the previous capture.
   public static void attributeTerms(long[] now, long[] atLastCapture, long[] changes, boolean firstBuild) {
      if (!firstBuild) {
         for (int i = 0; i < now.length; i++) {
            if (now[i] != atLastCapture[i]) {
               changes[i]++;
            }
         }
      }
      System.arraycopy(now, 0, atLastCapture, 0, now.length);
   }

   // Rolls the per-second window at most once a second; returns true when it rolled.
   public static boolean rollWindow(long nowNs) {
      if (winAtNs != 0L && nowNs - winAtNs < 1_000_000_000L) {
         return false;
      }
      double sec = winAtNs == 0L ? 1.0 : (nowNs - winAtNs) / 1e9;
      winAtNs = nowNs;
      for (int i = 0; i < COUNT; i++) {
         WIN_RATE[i] = Math.round((C[i] - WIN_PREV[i]) / sec);
         WIN_PREV[i] = C[i];
      }
      for (int i = 0; i < HT_COUNT; i++) {
         WIN_RATE_HT[i] = Math.round((HOTBAR_TERM_CHANGES[i] - WIN_PREV_HT[i]) / sec);
         WIN_PREV_HT[i] = HOTBAR_TERM_CHANGES[i];
      }
      return true;
   }

   public static int pct(long hits, long misses) {
      long total = hits + misses;
      return total == 0L ? -1 : (int)(hits * 100L / total);
   }

   // Top hotbar rebuild causes in the last window, e.g. "hearts2 items1"
   public static String topHotbarTerms(int max) {
      StringBuilder sb = new StringBuilder();
      boolean[] used = new boolean[HT_COUNT];
      for (int n = 0; n < max; n++) {
         int best = -1;
         for (int i = 0; i < HT_COUNT; i++) {
            if (!used[i] && WIN_RATE_HT[i] > 0 && (best < 0 || WIN_RATE_HT[i] > WIN_RATE_HT[best])) {
               best = i;
            }
         }
         if (best < 0) {
            break;
         }
         used[best] = true;
         if (sb.length() > 0) {
            sb.append(' ');
         }
         sb.append(HT_NAMES[best]).append(WIN_RATE_HT[best]);
      }
      return sb.length() == 0 ? "-" : sb.toString();
   }

   public static void resetSession() {
      System.arraycopy(C, 0, START, 0, COUNT);
      System.arraycopy(HOTBAR_TERM_CHANGES, 0, START_HT, 0, HT_COUNT);
      System.arraycopy(STATIC_TERM_CHANGES, 0, START_ST, 0, ST_COUNT);
      startHotbarFirst = hotbarFirstBuilds;
      startStaticFirst = staticFirstBuilds;
      io.github.aeterna.gpu.StagedBufferWarmPool.resetSessionPeaks();
   }

   public static String toJson() {
      StringBuilder sb = new StringBuilder(2048).append('{');
      sb.append("\"config\": {");
      appendBool(sb, "eventOverlays", eventOverlays, true);
      appendBool(sb, "hotbarVersioning", hotbarVersioning, false);
      appendBool(sb, "skipIdleThirdParty", skipIdleThirdParty, false);
      appendBool(sb, "tabLayer", tabLayer, false);
      appendBool(sb, "slotPlan", slotPlan, false);
      appendBool(sb, "tooltipCache", tooltipCache, false);
      appendBool(sb, "atlasBatch", atlasBatch, false);
      appendBool(sb, "atlasPresize", atlasPresize, false);
      appendBool(sb, "warmPoolPeak", warmPoolPeak, false);
      appendBool(sb, "zeroAllocFrame", zeroAllocFrame, false);
      appendBool(sb, "cameraOverlayPlan", cameraOverlayPlan, false);
      appendBool(sb, "bakeCrosshair", bakeCrosshair, false);
      appendBool(sb, "effectsTickBlink", effectsTickBlink, false);
      appendBool(sb, "contentHash", contentHash, false);
      appendBool(sb, "splitChurnLayers", splitChurnLayers, false);
      appendBool(sb, "attachedProbe", attachedProbe, false);
      appendBool(sb, "noDepthTargets", noDepthTargets, false);
      appendBool(sb, "freeTargetsWhenOff", freeTargetsWhenOff, false);
      appendBool(sb, "adaptiveThirdParty", adaptiveThirdParty, false);
      sb.append(", \"atlasMinSlots\": ").append(GuiAtlasBatch.MIN_ATLAS_SLOTS);
      sb.append("}, \"counters\": {");
      for (int i = 0; i < COUNT; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(NAMES[i]).append("\": ").append(C[i] - START[i]);
      }
      sb.append("}, \"tooltipHitPct\": ").append(pct(C[TOOLTIP_HITS] - START[TOOLTIP_HITS], C[TOOLTIP_MISSES] - START[TOOLTIP_MISSES]));
      sb.append(", \"hotbarFirstBuilds\": ").append(hotbarFirstBuilds - startHotbarFirst);
      sb.append(", \"hotbarTerms\": {");
      for (int i = 0; i < HT_COUNT; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(HT_NAMES[i]).append("\": ").append(HOTBAR_TERM_CHANGES[i] - START_HT[i]);
      }
      sb.append("}, \"staticFirstBuilds\": ").append(staticFirstBuilds - startStaticFirst);
      sb.append(", \"staticTerms\": {");
      for (int i = 0; i < ST_COUNT; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(ST_NAMES[i]).append("\": ").append(STATIC_TERM_CHANGES[i] - START_ST[i]);
      }
      sb.append("}, \"hudRegistry\": ").append(HudRegistryScan.toJson());
      sb.append(", \"thirdPartyCadence\": ").append(RetainedHudCache.cadenceJson());
      sb.append(", \"contentVolatile\": ").append(GuiContentHasher.volatileJson());
      sb.append(", \"retainedTargets\": ").append(RetainedHudCache.targetsJson());
      sb.append(", \"warmPool\": ").append(io.github.aeterna.gpu.StagedBufferWarmPool.peakJson());
      sb.append(", \"versions\": {\"hotbar\": ").append(HudVersions.hotbar)
         .append(", \"cooldowns\": ").append(HudVersions.cooldowns)
         .append(", \"tab\": ").append(HudVersions.tab)
         .append(", \"overlayDirty\": ").append(HudVersions.overlay)
         .append('}');
      return sb.append('}').toString();
   }

   private static void appendBool(StringBuilder sb, String name, boolean v, boolean first) {
      if (!first) {
         sb.append(", ");
      }
      sb.append('"').append(name).append("\": ").append(v);
   }

   public static String fmtBytes(long b) {
      if (b >= 1L << 20) {
         return String.format(Locale.ROOT, "%.1fM", b / 1048576.0);
      }
      return (b >> 10) + "K";
   }
}
