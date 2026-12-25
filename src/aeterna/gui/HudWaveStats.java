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
   public static boolean vignetteTickCache = true;
   // capture content hash: unchanged / empty->empty captures skip the GPU flush and the composite
   public static boolean contentHash = true;
   // Q17: a layer whose unit keys alone moved clears and re-extracts only those units (HudUnitRegions)
   public static volatile boolean partialUnits = true;
   // layers whose content changes >= Tunables.hudCompositeChurnLimit times a second are blitted directly, outside the composite
   public static boolean splitChurnLayers = true;
   // every layer key (vanilla units, attached-element probes, Engineer widgets) evaluated every frame; off = once per HUD tick
   public static boolean perFrameKeys = true;
   // with perFrameKeys: keys and widget hashes are recomputed only when an epoch moves (HUD tick, packets, settings, input,
   // screen, layout, POV, GUI size); between epochs only the frame-varying terms (partial tick / clock animations, chat,
   // frame-token widgets) are. Off = everything every frame.
   public static boolean epochKeys = true;
   // computes the full keys too on every reused frame and counts differences (epochVanillaMismatch / epochWidgetMismatch);
   // the full answer is used. Debug only.
   public static boolean epochKeysShadow = false;
   // third-party (SLEEP) layer extracted every frame, flushed only when its content hash changes; off = once per HUD tick
   public static boolean contentKeyed = true;
   // a layer whose last capture was volatile (glint, obfuscated text, picture-in-picture) is recaptured every frame; off =
   // the volatile capture is kept until the layer's key changes (frozen animation)
   public static boolean volatileRecapture = true;
   // blit UVs from x * guiScale / window size (texel-exact); off = x / guiWidth (resamples when the window size is not a
   // multiple of the GUI scale)
   public static boolean exactBlitUv = true;
   // EngineerHudCache.oncePerTick hashes also re-run in a frame where a packet was handled; off = once per HUD tick only
   public static boolean oncePerTickPackets = true;
   // retained HUD targets without a depth buffer unless a captured element's pipeline wants one
   public static boolean noDepthTargets = true;
   // destroy retained HUD targets + capture renderer while HUD Caching / the engine is off (persistent bypass)
   public static boolean freeTargetsWhenOff = true;
   // hotbar slots holding an animated (glint) item are left out of the hotbar capture and drawn live above its blit
   public static boolean liveHotbarSlots = true;
   // a layer whose last capture was volatile is extracted straight into the frame (no capture, flush or blit) until it
   // extracts non-volatile again
   public static boolean volatilePassThrough = true;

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
   public static final int ATTACH_PROBES = 31;
   public static final int ATTACH_PROBE_ELEMENTS = 32;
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
   public static final int CONTENT_KEYED_CAPTURES = 48;
   public static final int LIVE_KEY_CAPTURES = 49;
   public static final int DEPTH_TARGET_FLUSHES = 50;
   public static final int TARGETS_FREED = 51;
   public static final int TARGET_ALLOCS = 52;
   // Engineer layer captures slower than Tunables.hudSlowRebuildNs ([HUD][SLOW_REBUILD])
   public static final int SLOW_REBUILDS = 53;
   public static final int VOLATILE_RECAPTURES = 54;
   public static final int DISCARDED_CAPTURES = 55;
   public static final int STALE_RECAPTURES = 56;
   public static final int LIVE_SLOT_DRAWS = 57;
   public static final int LIVE_SLOT_CAPTURES = 58;
   public static final int LIVE_SLOT_CONFLICTS = 59;
   public static final int LIVE_SLOT_EXCEEDS = 60;
   public static final int PASS_THROUGH_LAYERS = 61;
   public static final int PASS_THROUGH_EXITS = 62;
   // frames whose keys were reused between epochs, shadow comparisons, differences found, widget stateHash calls
   public static final int EPOCH_REUSED_FRAMES = 63;
   public static final int EPOCH_SHADOW_CHECKS = 64;
   public static final int EPOCH_VANILLA_MISMATCH = 65;
   public static final int EPOCH_WIDGET_MISMATCH = 66;
   public static final int WIDGET_HASHES = 67;
   // overlay activity / camera overlay plan re-evaluated in a frame that handled packets, between gui ticks (latency #7, #12)
   public static final int OVERLAY_PACKET_RECHECKS = 68;
   public static final int CAMERA_PACKET_REPLANS = 69;
   // debug-HUD text (SnapshotLines): builds on the HUD pass, builds whose text changed (= layer re-captures), build time in ns
   public static final int SNAPSHOT_BUILDS = 70;
   public static final int SNAPSHOT_CHANGES = 71;
   public static final int SNAPSHOT_BUILD_NS = 72;
   // event-driven tab-list skin completion bumps observed by tabFingerprint (L01)
   public static final int TAB_SKIN_EPOCH_BUMPS = 73;
   // L18: client-thread data changes no packet/tick/setting/input announces (HudVersions.data), and Melody websocket rows applied
   public static final int DATA_EPOCH_BUMPS = 74;
   public static final int MELODY_SOCKET_APPLIED = 75;
   // a HudVersions.data writer found off the client thread (tripwire: its state races the HUD)
   public static final int DATA_OFF_THREAD = 76;
   // camera-overlay plan remade mid-tick because first-person-ness changed (F5 at a frame start, L16, or another mod)
   public static final int CAMERA_TYPE_REPLANS = 77;
   // P62: capture renderer closes (destroy only: resource reload / cache clears), never a persistent bypass
   public static final int CAPTURE_RENDERER_CLOSES = 78;
   // Q11: EngineerHudCache fingerprint frames that hashed only the live widgets / walked every widget, and live widgets hashed
   public static final int ENG_LIVE_FOLD_FRAMES = 79;
   public static final int ENG_FULL_FOLD_FRAMES = 80;
   public static final int ENG_LIVE_WIDGETS = 81;
   public static final int COUNT = 82;
   public static final String[] NAMES = {
      "overlayDirtyMarks", "overlayRecomputes", "rebuildHotbar", "rebuildThirdParty", "rebuildEngStatic", "rebuildEngSlow", "rebuildEngFast",
      "rebuildStaticPackets", "rebuildComposite", "thirdPartySkips", "tabRebuilds", "tabFrames", "tabSkinChanges", "slotPlanRebuilds",
      "slotEntryRecomputes", "slotPlannedDraws", "slotCompatPosts", "tooltipHits", "tooltipMisses", "tooltipAnimated", "atlasBatchedItems",
      "atlasBatchPasses", "atlasDirectDraws", "atlasPresized", "strataSkipped", "blitStateRebuilds", "blitStateReuses", "povHideTransitions",
      "povHiddenFrames", "cameraFastFrames", "cameraFullFrames", "attachProbes", "attachProbeElements", "hotbarIdenticalResends",
      "hotbarVersionSeen", "tabVersionSeen", "hotbarUnversionedChanges", "tabHeartBlinkTicks", "vignetteReplays", "vignetteRecomputes",
      "vignetteSuppressed", "contentCompared", "contentUnchanged", "contentEmptySkips", "contentChanged", "contentVolatile", "compositeSkips",
      "compositeSplitFrames", "contentKeyedCaptures", "liveKeyCaptures", "depthTargetFlushes", "targetsFreed", "targetAllocs", "slowRebuilds",
      "volatileRecaptures", "discardedCaptures", "staleRecaptures", "liveSlotDraws", "liveSlotCaptures", "liveSlotConflicts", "liveSlotExceeds",
      "passThroughLayers", "passThroughExits", "epochReusedFrames", "epochShadowChecks", "epochVanillaMismatch",
      "epochWidgetMismatch", "widgetHashes", "overlayPacketRechecks", "cameraPacketReplans", "snapshotBuilds", "snapshotChanges",
      "snapshotBuildNs", "tabSkinEpochBumps", "dataEpochBumps", "melodySocketApplied", "dataOffThread", "cameraTypeReplans", "captureRendererCloses",
      "engLiveFoldFrames", "engFullFoldFrames", "engLiveWidgets"
   };
   public static final long[] C = new long[COUNT];

   // Unit key terms (HudKeys.KT_*): on every unit capture, each of the unit's terms that differs from its value at the
   // unit's previous capture is counted (prof "unitTerms").
   public static final long[] TERM_CHANGES = new long[HudKeys.KT_COUNT];
   public static final long[] UNIT_FIRST_BUILDS = new long[HudUnits.UNIT_COUNT];

   // First cause of every keyed-layer capture (hotbar, static): exactly one per capture, so the counts sum to the layer's
   // rebuilds. Terms in vanilla draw order, then the non-term key inputs. "unattributed" = the key moved with no known input
   // moving (an input missing from this attribution).
   public static final int CAUSE_LIVE = HudKeys.KT_COUNT;
   public static final int CAUSE_FIRST_BUILD = CAUSE_LIVE + HudUnits.UNIT_COUNT;
   public static final int CAUSE_STALE = CAUSE_FIRST_BUILD + 1;
   public static final int CAUSE_VOLATILE = CAUSE_STALE + 1;
   public static final int CAUSE_POV_HIDE = CAUSE_VOLATILE + 1;
   public static final int CAUSE_ATTACHED = CAUSE_POV_HIDE + 1;
   public static final int CAUSE_UNATTRIBUTED = CAUSE_ATTACHED + 1;
   public static final int CAUSE_COUNT = CAUSE_UNATTRIBUTED + 1;
   public static final String[] CAUSE_NAMES = causeNames();
   // [0] = hotbar layer, [1] = static layer
   public static final long[][] FIRST_CAUSE = new long[2][CAUSE_COUNT];
   private static final long[][] START_CAUSE = new long[2][CAUSE_COUNT];
   private static final long[][] WIN_PREV_CAUSE = new long[2][CAUSE_COUNT];
   public static final long[][] WIN_RATE_CAUSE = new long[2][CAUSE_COUNT];

   private static String[] causeNames() {
      String[] n = new String[CAUSE_COUNT];
      System.arraycopy(HudKeys.KT_NAMES, 0, n, 0, HudKeys.KT_COUNT);
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         n[CAUSE_LIVE + u] = "live:" + HudUnits.NAMES[u];
      }
      n[CAUSE_FIRST_BUILD] = "firstBuild";
      n[CAUSE_STALE] = "stale";
      n[CAUSE_VOLATILE] = "volatile";
      n[CAUSE_POV_HIDE] = "povHide";
      n[CAUSE_ATTACHED] = "attached";
      n[CAUSE_UNATTRIBUTED] = "unattributed";
      return n;
   }

   /** The first input of a keyed layer's key that moved since its previous capture (pure; called before the capture). */
   public static int firstCause(int layerId, boolean firstBuild, boolean stale, boolean keyed, long[] unitKeys, long[] terms, long[] termsAtCapture,
                                boolean povHide, boolean povHideAtCapture, long attached, long attachedAtCapture) {
      if (firstBuild) {
         return CAUSE_FIRST_BUILD;
      }
      if (stale) {
         return CAUSE_STALE;
      }
      if (!keyed) {
         return CAUSE_VOLATILE;
      }
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         if (HudUnits.LAYER[u] != layerId) {
            continue;
         }
         if (unitKeys[u] == HudKeys.LIVE) {
            return CAUSE_LIVE + u;
         }
         for (int i = 0; i < HudKeys.KT_COUNT; i++) {
            if (HudKeys.TERM_UNIT[i] == u && terms[i] != termsAtCapture[i]) {
               return i;
            }
         }
      }
      if (povHide != povHideAtCapture) {
         return CAUSE_POV_HIDE;
      }
      if (attached != attachedAtCapture) {
         return CAUSE_ATTACHED;
      }
      return CAUSE_UNATTRIBUTED;
   }

   public static void countFirstCause(int layerSlot, int cause) {
      FIRST_CAUSE[layerSlot][cause]++;
   }

   // Top first causes of a layer in the last window, e.g. "itemModels946 heartAnim20"
   public static String topCauses(int layerSlot, int max) {
      long[] rate = WIN_RATE_CAUSE[layerSlot];
      StringBuilder sb = new StringBuilder();
      long prevBest = Long.MAX_VALUE;
      int prevIdx = -1;
      for (int n = 0; n < max; n++) {
         int best = -1;
         for (int i = 0; i < CAUSE_COUNT; i++) {
            long r = rate[i];
            boolean after = r < prevBest || r == prevBest && i > prevIdx;
            if (r > 0 && after && (best < 0 || r > rate[best])) {
               best = i;
            }
         }
         if (best < 0) {
            break;
         }
         prevBest = rate[best];
         prevIdx = best;
         if (sb.length() > 0) {
            sb.append(' ');
         }
         sb.append(CAUSE_NAMES[best]).append(rate[best]);
      }
      return sb.length() == 0 ? "-" : sb.toString();
   }

   // ---- per-frame cost of the per-frame key evaluation (H-V1), content-keyed extraction (H-V7) and captures ----
   public static final int FC_KEYS = 0;
   public static final int FC_CONTENT_KEYED = 1;
   public static final int FC_CAPTURES = 2;
   public static final int FC_ENGINEER_KEYS = 3;
   public static final int FC_LIVE_SLOTS = 4;
   public static final int FC_PASS_THROUGH = 5;
   public static final int FC_COUNT = 6;
   public static final String[] FC_NAMES = {"keys", "contentKeyed", "captures", "engineerKeys", "liveSlots", "passThrough"};
   private static final long[] FC_SUM = new long[FC_COUNT];
   private static final long[] FC_MAX = new long[FC_COUNT];
   private static final long[] FC_SESSION_SUM = new long[FC_COUNT];
   private static final long[] FC_SESSION_MAX = new long[FC_COUNT];
   private static long fcFrames;
   private static long fcSessionFrames;
   // last 1 s window: avg / max microseconds per frame
   public static final double[] FC_WIN_AVG_US = new double[FC_COUNT];
   public static final double[] FC_WIN_MAX_US = new double[FC_COUNT];

   public static void frameCost(int part, long ns) {
      FC_SUM[part] += ns;
      if (ns > FC_MAX[part]) {
         FC_MAX[part] = ns;
      }
      FC_SESSION_SUM[part] += ns;
      if (ns > FC_SESSION_MAX[part]) {
         FC_SESSION_MAX[part] = ns;
      }
   }

   public static void frameCostFrame() {
      fcFrames++;
      fcSessionFrames++;
   }

   // ---- session (prof) baselines ----
   private static final long[] START = new long[COUNT];
   private static final long[] START_TERMS = new long[HudKeys.KT_COUNT];
   private static long startDynamicModelResolves;
   private static final long[] START_FIRST = new long[HudUnits.UNIT_COUNT];

   // ---- 1 s window for the debug overlay ----
   private static final long[] WIN_PREV = new long[COUNT];
   public static final long[] WIN_RATE = new long[COUNT];
   private static long winAtNs;

   private HudWaveStats() {
   }

   public static void inc(int counter) {
      C[counter]++;
   }

   public static void add(int counter, long n) {
      C[counter] += n;
   }

   // Compares the unit's term hashes at this capture against the ones at its previous capture.
   public static void attributeUnitTerms(int unit, long[] now, long[] atLastCapture, boolean firstBuild) {
      for (int i = 0; i < now.length; i++) {
         if (HudKeys.TERM_UNIT[i] != unit) {
            continue;
         }
         if (!firstBuild && now[i] != atLastCapture[i]) {
            TERM_CHANGES[i]++;
         }
         atLastCapture[i] = now[i];
      }
      if (firstBuild) {
         UNIT_FIRST_BUILDS[unit]++;
      }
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
      for (int l = 0; l < 2; l++) {
         for (int i = 0; i < CAUSE_COUNT; i++) {
            WIN_RATE_CAUSE[l][i] = Math.round((FIRST_CAUSE[l][i] - WIN_PREV_CAUSE[l][i]) / sec);
            WIN_PREV_CAUSE[l][i] = FIRST_CAUSE[l][i];
         }
      }
      long frames = Math.max(1L, fcFrames);
      for (int i = 0; i < FC_COUNT; i++) {
         FC_WIN_AVG_US[i] = FC_SUM[i] / 1000.0 / frames;
         FC_WIN_MAX_US[i] = FC_MAX[i] / 1000.0;
         FC_SUM[i] = 0L;
         FC_MAX[i] = 0L;
      }
      fcFrames = 0L;
      return true;
   }

   public static int pct(long hits, long misses) {
      long total = hits + misses;
      return total == 0L ? -1 : (int)(hits * 100L / total);
   }

   public static void resetSession() {
      System.arraycopy(C, 0, START, 0, COUNT);
      System.arraycopy(TERM_CHANGES, 0, START_TERMS, 0, HudKeys.KT_COUNT);
      startDynamicModelResolves = HudKeys.dynamicModelResolves;
      System.arraycopy(UNIT_FIRST_BUILDS, 0, START_FIRST, 0, HudUnits.UNIT_COUNT);
      for (int l = 0; l < 2; l++) {
         System.arraycopy(FIRST_CAUSE[l], 0, START_CAUSE[l], 0, CAUSE_COUNT);
      }
      java.util.Arrays.fill(FC_SESSION_SUM, 0L);
      java.util.Arrays.fill(FC_SESSION_MAX, 0L);
      fcSessionFrames = 0L;
      io.github.aeterna.gpu.StagedBufferWarmPool.resetSessionPeaks();
      HudUnitRegions.resetCounters();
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
      appendBool(sb, "contentHash", contentHash, false);
      appendBool(sb, "partialUnits", partialUnits, false);
      appendBool(sb, "splitChurnLayers", splitChurnLayers, false);
      appendBool(sb, "noDepthTargets", noDepthTargets, false);
      appendBool(sb, "freeTargetsWhenOff", freeTargetsWhenOff, false);
      appendBool(sb, "perFrameKeys", perFrameKeys, false);
      appendBool(sb, "epochKeys", epochKeys, false);
      appendBool(sb, "epochKeysShadow", epochKeysShadow, false);
      appendBool(sb, "contentKeyed", contentKeyed, false);
      appendBool(sb, "volatileRecapture", volatileRecapture, false);
      appendBool(sb, "exactBlitUv", exactBlitUv, false);
      appendBool(sb, "oncePerTickPackets", oncePerTickPackets, false);
      appendBool(sb, "liveHotbarSlots", liveHotbarSlots, false);
      appendBool(sb, "volatilePassThrough", volatilePassThrough, false);
      appendBool(sb, "vignetteTickCache", vignetteTickCache, false);
      sb.append(", \"atlasMinSlots\": ").append(GuiAtlasBatch.MIN_ATLAS_SLOTS);
      sb.append("}, \"counters\": {");
      for (int i = 0; i < COUNT; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(NAMES[i]).append("\": ").append(C[i] - START[i]);
      }
      sb.append("}, \"tooltipHitPct\": ").append(pct(C[TOOLTIP_HITS] - START[TOOLTIP_HITS], C[TOOLTIP_MISSES] - START[TOOLTIP_MISSES]));
      sb.append(", \"unitTerms\": {");
      for (int i = 0; i < HudKeys.KT_COUNT; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(HudUnits.NAMES[HudKeys.TERM_UNIT[i]]).append('.').append(HudKeys.KT_NAMES[i]).append("\": ")
            .append(TERM_CHANGES[i] - START_TERMS[i]);
      }
      sb.append("}, \"unitFirstBuilds\": {");
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         if (u > 0) {
            sb.append(", ");
         }
         sb.append('"').append(HudUnits.NAMES[u]).append("\": ").append(UNIT_FIRST_BUILDS[u] - START_FIRST[u]);
      }
      sb.append("}, \"firstCause\": {");
      for (int l = 0; l < 2; l++) {
         sb.append(l == 0 ? "\"hotbar\": {" : ", \"static\": {");
         boolean first = true;
         for (int i = 0; i < CAUSE_COUNT; i++) {
            long n = FIRST_CAUSE[l][i] - START_CAUSE[l][i];
            if (n == 0L) {
               continue;
            }
            if (!first) {
               sb.append(", ");
            }
            first = false;
            sb.append('"').append(CAUSE_NAMES[i]).append("\": ").append(n);
         }
         sb.append('}');
      }
      sb.append("}, \"frameCost\": {\"frames\": ").append(fcSessionFrames);
      for (int i = 0; i < FC_COUNT; i++) {
         sb.append(", \"").append(FC_NAMES[i]).append("\": {\"avgUs\": ")
            .append(String.format(Locale.ROOT, "%.2f", FC_SESSION_SUM[i] / 1000.0 / Math.max(1L, fcSessionFrames)))
            .append(", \"maxUs\": ").append(String.format(Locale.ROOT, "%.1f", FC_SESSION_MAX[i] / 1000.0)).append('}');
      }
      sb.append(", \"dynamicModelResolves\": ").append(HudKeys.dynamicModelResolves - startDynamicModelResolves);
      sb.append(", \"componentHashMisses\": ").append(HudKeys.componentHashMisses);
      sb.append("}, \"hudRegistry\": ").append(HudRegistryScan.toJson());
      sb.append(", \"contentVolatile\": ").append(GuiContentHasher.volatileJson());
      sb.append(", \"partialUnits\": ").append(HudUnitRegions.json());
      sb.append(", \"retainedTargets\": ").append(RetainedHudCache.targetsJson());
      sb.append(", \"warmPool\": ").append(io.github.aeterna.gpu.StagedBufferWarmPool.peakJson());
      sb.append(", \"versions\": {\"hotbar\": ").append(HudVersions.hotbar)
         .append(", \"scoreboard\": ").append(HudVersions.scoreboard)
         .append(", \"tab\": ").append(HudVersions.tab)
         .append(", \"packets\": ").append(HudVersions.packets)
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
