package io.github.aeterna.gui;

import java.util.Locale;

// Render Engine > GUI Engine switches; counters for the GUI Engine HUD, prof "guiWave" and windows.jsonl "gui". Render thread only.
public final class GuiWaveStats {
   public static boolean obfuscatedAsciiOnly = false;
   public static boolean tooltipContributors = true;
   public static boolean itemModelInputs = true;
   public static boolean itemCacheShadow = false;
   public static boolean slotPlanPerProvider = true;
   public static boolean slotPlanShadow = false;
   public static boolean slotHiddenTail = true;
   public static boolean atlasGlintReplay = true;
   public static boolean skipMenuBlur = false;

   public static final int ATLAS_DEFERRED = 0;
   public static final int ATLAS_FLUSH_PASSES = 1;
   public static final int ATLAS_BOUNDS_FALLBACK = 2;
   public static final int ATLAS_DIRECT = 3;
   public static final int ATLAS_NO_EXTENTS_FALLBACK = 4;
   public static final int OBF_VANILLA = 5;
   public static final int OBF_ASCII = 6;
   public static final int TIP_CONTRIB_INVALIDATIONS = 7;
   public static final int ITEM_KEY_DYNAMIC = 8;
   public static final int ITEM_BYPASS_UNCACHEABLE = 9;
   public static final int ITEM_DYNAMIC_MISS = 10;
   public static final int ITEM_SHADOW_CHECKS = 11;
   public static final int ITEM_SHADOW_MISMATCH = 12;
   public static final int SLOT_PROVIDER_REPLANS = 13;
   public static final int SLOT_PROVIDER_SKIPS = 14;
   public static final int SLOT_SHADOW_CHECKS = 15;
   public static final int SLOT_SHADOW_MISMATCH = 16;
   public static final int SLOT_HIDDEN_TAILS = 17;
   public static final int SCREEN_RELEASES = 18;
   public static final int ITEM_UNKNOWN_MODEL = 19;
   // atlas draws of items vanilla marks animated (glint Polydium can't bake: block-lit models; animated sprites): every frame
   public static final int ATLAS_ANIMATED = 20;
   // animated cells drawn from their kept vertices (GuiGlintReplay), vertices (re)built, or drawn by vanilla instead
   public static final int ATLAS_GLINT_REPLAYED = 21;
   public static final int ATLAS_GLINT_BUILT = 22;
   public static final int ATLAS_GLINT_FALLBACK = 23;
   public static final int COUNT = 24;
   public static final String[] NAMES = {
      "atlasDeferred", "atlasFlushPasses", "atlasBoundsFallback", "atlasDirect", "atlasNoExtentsFallback",
      "obfVanilla", "obfAscii", "tooltipContributorInvalidations",
      "itemKeyDynamic", "itemBypassUncacheable", "itemDynamicMiss", "itemShadowChecks", "itemShadowMismatch",
      "slotProviderReplans", "slotProviderSkips", "slotShadowChecks", "slotShadowMismatch", "slotHiddenTails",
      "screenReleases", "itemUnknownModel", "atlasAnimated", "atlasGlintReplayed", "atlasGlintBuilt", "atlasGlintFallback"
   };

   public static final long[] C = new long[COUNT];
   private static final long[] SESSION_START = new long[COUNT];
   private static final long[] WIN_FROM = new long[COUNT];
   public static final long[] WIN_RATE = new long[COUNT];
   private static final long[] PROF_WIN_FROM = new long[COUNT];

   private GuiWaveStats() {
   }

   public static void inc(int c) {
      C[c]++;
   }

   public static void add(int c, long n) {
      C[c] += n;
   }

   // 1 s overlay window
   public static void rollWindow() {
      for (int i = 0; i < COUNT; i++) {
         WIN_RATE[i] = C[i] - WIN_FROM[i];
         WIN_FROM[i] = C[i];
      }
   }

   public static void resetSession() {
      System.arraycopy(C, 0, SESSION_START, 0, COUNT);
      System.arraycopy(C, 0, PROF_WIN_FROM, 0, COUNT);
      io.github.aeterna.latency.CursorReleaseTimer.resetSession();
   }

   public static String config() {
      return String.format(
         Locale.ROOT,
         "{\"obfuscatedAsciiOnly\": %b, \"tooltipContributors\": %b, \"itemModelInputs\": %b, \"itemCacheShadow\": %b, "
            + "\"slotPlanPerProvider\": %b, \"slotPlanShadow\": %b, \"slotHiddenTail\": %b, \"atlasGlintReplay\": %b, \"atlasGlintGate\": \"%s\"}",
         obfuscatedAsciiOnly, tooltipContributors, itemModelInputs, itemCacheShadow,
         slotPlanPerProvider, slotPlanShadow, slotHiddenTail, atlasGlintReplay, GuiGlintReplay.gateState()
      );
   }

   // whole-session section of the prof summary
   public static String toJson() {
      StringBuilder sb = new StringBuilder(1024);
      sb.append("{\"config\": ").append(config()).append(", \"counters\": {");
      for (int i = 0; i < COUNT; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(NAMES[i]).append("\": ").append(C[i] - SESSION_START[i]);
      }
      sb.append("}, \"itemModels\": ").append(io.github.aeterna.ItemModelInputs.describeJson());
      sb.append(", \"tooltipContributors\": ").append(TooltipCache.contributorsJson());
      sb.append(", \"cursorRelease\": ").append(io.github.aeterna.latency.CursorReleaseTimer.toJson());
      sb.append('}');
      return sb.toString();
   }

   // per-second deltas for the windows.jsonl "gui" field (only non-zero counters)
   public static String windowJson() {
      StringBuilder sb = new StringBuilder(256);
      sb.append('{');
      boolean first = true;
      for (int i = 0; i < COUNT; i++) {
         long d = C[i] - PROF_WIN_FROM[i];
         PROF_WIN_FROM[i] = C[i];
         if (d == 0) {
            continue;
         }
         if (!first) {
            sb.append(',');
         }
         first = false;
         sb.append('"').append(NAMES[i]).append("\":").append(d);
      }
      return sb.append('}').toString();
   }

   // overlay lines (1 Hz)
   public static String line1() {
      long[] r = WIN_RATE;
      return String.format(
         Locale.ROOT,
         "GUI/s atlas defer %d passes %d animated %d (glint replay %d built %d fb %d) bounds-fb %d noext-fb %d direct %d | §k vanilla %d ascii %d%s | tip contrib inval %d",
         r[ATLAS_DEFERRED], r[ATLAS_FLUSH_PASSES], r[ATLAS_ANIMATED], r[ATLAS_GLINT_REPLAYED], r[ATLAS_GLINT_BUILT], r[ATLAS_GLINT_FALLBACK],
         r[ATLAS_BOUNDS_FALLBACK], r[ATLAS_NO_EXTENTS_FALLBACK], r[ATLAS_DIRECT],
         r[OBF_VANILLA], r[OBF_ASCII], obfuscatedAsciiOnly ? " (ASCII ON)" : "", r[TIP_CONTRIB_INVALIDATIONS]
      );
   }

   public static String line2() {
      long[] r = WIN_RATE;
      return String.format(
         Locale.ROOT,
         "Item/s dyn %d dyn-miss %d bypass %d unknown %d | shadow %d/%d (tot mism %d) | %s",
         r[ITEM_KEY_DYNAMIC], r[ITEM_DYNAMIC_MISS], r[ITEM_BYPASS_UNCACHEABLE], r[ITEM_UNKNOWN_MODEL],
         r[ITEM_SHADOW_MISMATCH], r[ITEM_SHADOW_CHECKS], C[ITEM_SHADOW_MISMATCH], io.github.aeterna.ItemModelInputs.describe()
      );
   }

   public static String line3() {
      long[] r = WIN_RATE;
      return String.format(
         Locale.ROOT,
         "Slot/s prov replan %d skip %d hidden-tail %d | shadow %d/%d (tot mism %d) | screen releases %d",
         r[SLOT_PROVIDER_REPLANS], r[SLOT_PROVIDER_SKIPS], r[SLOT_HIDDEN_TAILS], r[SLOT_SHADOW_MISMATCH], r[SLOT_SHADOW_CHECKS],
         C[SLOT_SHADOW_MISMATCH], C[SCREEN_RELEASES]
      );
   }
}
