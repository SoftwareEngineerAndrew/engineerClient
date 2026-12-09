package io.github.aeterna.prof;

import io.github.aeterna.gui.RetainedHudCache;
import org.jspecify.annotations.Nullable;

/**
 * Fixed 12-bucket classification for RenderPearl render passes.
 * Zero-allocation classification on the Render thread.
 */
public final class ProfPassBucket {
   public static final int TERRAIN_SOLID = 0;
   public static final int TERRAIN_TRANSLUCENT = 1;
   public static final int SKY = 2;
   public static final int ENTITIES_AND_FEATURES = 3;
   public static final int AETERNA_RETAINED_WORLD = 4;
   public static final int PARTICLES = 5;
   public static final int BLOCK_ENTITIES_SKULLS = 6;
   public static final int WEATHER_OUTLINES_OVERLAYS = 7;
   public static final int HUD_RETAINED_CAPTURE = 8;
   public static final int GUI_HUD_BLIT = 9;
   public static final int GUI_SCREENS = 10;
   public static final int SWAPCHAIN_BLIT = 11;
   public static final int OTHER_PASSES = 12;
   public static final int COUNT = 13;

   public static final String[] NAMES = {
      "TERRAIN_SOLID",
      "TERRAIN_TRANSLUCENT",
      "SKY",
      "ENTITIES_AND_FEATURES",
      "AETERNA_RETAINED_WORLD",
      "PARTICLES",
      "BLOCK_ENTITIES_SKULLS",
      "WEATHER_OUTLINES_OVERLAYS",
      "HUD_RETAINED_CAPTURE",
      "GUI_HUD_BLIT",
      "GUI_SCREENS",
      "SWAPCHAIN_BLIT",
      "OTHER_PASSES"
   };

   private ProfPassBucket() {
   }

   // Label -> bucket memo: the substring scan below was ~2% of mod CPU at 2,000+ FPS (profiler observer effect).
   // GUI labels memoize as GUI_ANY and are split into screens/HUD at lookup time.
   private static final int GUI_ANY = -1;
   private static final int MEMO_LIMIT = 1024;
   private static final java.util.HashMap<String, Integer> MEMO = new java.util.HashMap<>(256);

   public static int classify(@Nullable String label) {
      if (RetainedHudCache.isFlushing()) {
         return HUD_RETAINED_CAPTURE;
      }
      if (label == null || label.isEmpty()) {
         return OTHER_PASSES;
      }
      Integer known = MEMO.get(label);
      int bucket;
      if (known != null) {
         bucket = known;
      } else {
         bucket = classifyUncached(label);
         if (MEMO.size() < MEMO_LIMIT) {
            MEMO.put(label, bucket);
         }
      }
      return bucket == GUI_ANY ? (AeternaProfiler.isScreenOpen() ? GUI_SCREENS : GUI_HUD_BLIT) : bucket;
   }

   private static int classifyUncached(String label) {
      // Fast substring checks ordered by frequency in MC 26.3 + Sodium + Polydium + Aeterna
      if (containsIgnoreCase(label, "gui") || containsIgnoreCase(label, "hud") || containsIgnoreCase(label, "screen")) {
         return GUI_ANY;
      }
      if (containsIgnoreCase(label, "aeterna")) {
         return AETERNA_RETAINED_WORLD;
      }
      if (containsIgnoreCase(label, "translucent") || containsIgnoreCase(label, "oit") || containsIgnoreCase(label, "tripwire")) {
         return TERRAIN_TRANSLUCENT;
      }
      if (containsIgnoreCase(label, "terrain") || containsIgnoreCase(label, "chunk") || containsIgnoreCase(label, "solid") || containsIgnoreCase(label, "cutout") || containsIgnoreCase(label, "main")) {
         return TERRAIN_SOLID;
      }
      if (containsIgnoreCase(label, "sky") || containsIgnoreCase(label, "cloud")) {
         return SKY;
      }
      if (containsIgnoreCase(label, "particle")) {
         return PARTICLES;
      }
      if (containsIgnoreCase(label, "block_entit") || containsIgnoreCase(label, "skull")) {
         return BLOCK_ENTITIES_SKULLS;
      }
      if (containsIgnoreCase(label, "entit") || containsIgnoreCase(label, "feature") || containsIgnoreCase(label, "hand") || containsIgnoreCase(label, "item")) {
         return ENTITIES_AND_FEATURES;
      }
      if (containsIgnoreCase(label, "weather") || containsIgnoreCase(label, "outline") || containsIgnoreCase(label, "post") || containsIgnoreCase(label, "blit") || containsIgnoreCase(label, "overlay")) {
         return WEATHER_OUTLINES_OVERLAYS;
      }
      return OTHER_PASSES;
   }

   private static boolean containsIgnoreCase(String haystack, String needle) {
      int nLen = needle.length();
      int max = haystack.length() - nLen;
      for (int i = 0; i <= max; i++) {
         if (haystack.regionMatches(true, i, needle, 0, nLen)) {
            return true;
         }
      }
      return false;
   }
}
