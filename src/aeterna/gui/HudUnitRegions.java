package io.github.aeterna.gui;

import net.minecraft.client.gui.navigation.ScreenRectangle;
import net.minecraft.client.renderer.state.gui.GuiElementRenderState;
import net.minecraft.client.renderer.state.gui.ScreenArea;
import org.jspecify.annotations.Nullable;

/**
 * Q17 partial recapture of the vanilla HUD layers (hotbar+bars, static packets). Every element a capture extracts is attributed
 * to the HudUnits unit being extracted (unit boundaries set by HudRetainedCacheMixin around vanilla's calls); per unit this
 * keeps its tile footprint (GuiTileMask grid, already 1 px dilated by mark) and its own content hash. When only some units' keys
 * moved, RetainedHudCache clears just the tiles of the redraw set and re-extracts only those units into the kept target:
 *   redraw set = moved units, closed under "old tiles intersect the cleared region" (anything sharing a cleared tile is redrawn
 *   in vanilla order, so overlaps compose exactly as a full capture would); after extraction a unit whose new tiles reach a tile
 *   of a unit outside the set makes the capture fall back to a full one. Client/render thread only.
 */
public final class HudUnitRegions {
   public static final int NONE = -1;
   // elements outside any unit (a mod drawing between vanilla's calls), one slot per layer: never redrawn by a partial
   static final int REST_HOTBAR = HudUnits.UNIT_COUNT;
   static final int REST_STATIC = HudUnits.UNIT_COUNT + 1;
   static final int SLOTS = HudUnits.UNIT_COUNT + 2;

   // capture being attributed (set only while a vanilla layer capture extracts)
   static boolean active;
   static int current = NONE;
   static int rest = REST_HOTBAR;
   // a partial capture got an element for a slot it does not redraw (a mod drawing outside vanilla's calls): full fallback
   static boolean stray;
   static boolean partial;
   static int redrawSet;

   // per slot: tiles, hash, element count, volatile/depth flags of the last capture that extracted it
   static final long[][] MASK = new long[SLOTS][];
   static final long[][] NEW_MASK = new long[SLOTS][];
   static final GuiContentHasher[] HASHER = new GuiContentHasher[SLOTS];
   static final long[] HASH = new long[SLOTS];
   static final int[] ELEMENTS = new int[SLOTS];
   static final boolean[] EXTRACTED = new boolean[SLOTS];
   // geometry the masks were built with, per layer (-1 = no valid regions for that layer)
   static final int[] GEOMETRY = new int[RetainedHudCache.LAYER_COUNT];

   static {
      java.util.Arrays.fill(GEOMETRY, -1);
   }
   static int tileSize;
   static int cols;
   static int rows;
   static int words;

   // counters (prof hudWave + HUD Engine overlay)
   public static long partialCaptures;
   public static long partialUnchanged;
   public static long partialUnitsRedrawn;
   public static long partialTilesCleared;
   public static long fallbackOverlap;
   public static long fallbackGrew;
   public static long fallbackOther;
   public static long fullCaptures;
   public static final long[] REDRAWN_BY_UNIT = new long[SLOTS];

   private HudUnitRegions() {
   }

   static int geometryKey() {
      return GuiTileMask.tile * 31 * 31 * 31 + GuiTileMask.cols * 31 * 31 + GuiTileMask.rows * 31 + GuiTileMask.words;
   }

   static int len() {
      return rows * words;
   }

   // begin attributing a capture with the current GuiTileMask geometry
   static int restSlot(int layerId) {
      return layerId == RetainedHudCache.LAYER_HOTBAR_BARS ? REST_HOTBAR : REST_STATIC;
   }

   static void begin(int layerId, boolean partial, int redrawSet) {
      tileSize = GuiTileMask.tile;
      cols = GuiTileMask.cols;
      rows = GuiTileMask.rows;
      words = GuiTileMask.words;
      int n = len();
      rest = restSlot(layerId);
      HudUnitRegions.partial = partial;
      HudUnitRegions.redrawSet = redrawSet;
      for (int s = 0; s < SLOTS; s++) {
         if (NEW_MASK[s] == null || NEW_MASK[s].length < n) {
            NEW_MASK[s] = new long[Math.max(n, 1)];
         } else {
            GuiTileMask.clear(NEW_MASK[s], n);
         }
         if (HASHER[s] == null) {
            HASHER[s] = new GuiContentHasher();
         }
         EXTRACTED[s] = !partial || s < HudUnits.UNIT_COUNT && (redrawSet & 1 << s) != 0;
         if (EXTRACTED[s]) {
            HASHER[s].begin();
         }
      }
      current = rest;
      stray = false;
      active = true;
   }

   static void end() {
      active = false;
      current = NONE;
   }

   public static void setUnit(int unit) {
      if (active) {
         current = unit < 0 ? rest : unit;
      }
   }

   public static boolean attributing() {
      return active;
   }

   // HudRetainedCacheMixin around one unit's vanilla call: false = a partial capture that does not redraw this unit (skip the
   // call); otherwise its elements are attributed to the unit until exit(). No effect outside a vanilla layer capture.
   public static boolean enter(int unit) {
      if (!active) {
         return true;
      }
      if (partial && (redrawSet & 1 << unit) == 0) {
         return false;
      }
      current = unit;
      return true;
   }

   public static void exit() {
      if (active) {
         current = rest;
      }
   }

   // GuiRenderStateFlagMixin: an accepted element of the capture state
   public static void add(@Nullable ScreenRectangle bounds, ScreenArea area, int stratum) {
      int s = current < 0 ? rest : current;
      if (!EXTRACTED[s]) {
         stray = true;
         return;
      }
      HASHER[s].add(area, stratum);
      mark(s, bounds);
   }

   public static void addDirect(@Nullable ScreenRectangle bounds, GuiElementRenderState element, int stratum) {
      int s = current < 0 ? rest : current;
      if (!EXTRACTED[s]) {
         stray = true;
         return;
      }
      HASHER[s].addDirect(element, stratum);
      mark(s, bounds);
   }

   private static void mark(int s, @Nullable ScreenRectangle b) {
      if (b == null) {
         // unbounded element: its unit covers the whole grid (any partial touching it falls back)
         java.util.Arrays.fill(NEW_MASK[s], 0, len(), -1L);
         return;
      }
      if (b.left() < b.right() && b.top() < b.bottom()) {
         GuiTileMask.mark(NEW_MASK[s], tileSize, cols, rows, words, b.left(), b.top(), b.right(), b.bottom());
      }
   }

   static boolean intersects(long[] a, long[] b, int n) {
      for (int i = 0; i < n; i++) {
         if ((a[i] & b[i]) != 0L) {
            return true;
         }
      }
      return false;
   }

   static boolean isEmpty(long[] a, int n) {
      for (int i = 0; i < n; i++) {
         if (a[i] != 0L) {
            return false;
         }
      }
      return true;
   }

   static int bits(long[] a, int n) {
      int c = 0;
      for (int i = 0; i < n; i++) {
         c += Long.bitCount(a[i]);
      }
      return c;
   }

   // after a successful full capture of a layer: every unit's new tiles/hash become the kept ones
   static void commitFull(int layerId) {
      int n = len();
      for (int s = 0; s < SLOTS; s++) {
         if (!inLayer(s, layerId)) {
            continue;
         }
         keep(s, n);
      }
      GEOMETRY[layerId] = geometryKey();
      fullCaptures++;
   }

   // after a partial capture: only the redrawn units change
   static void commitPartial(int layerId, int redrawSet) {
      int n = len();
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         if ((redrawSet & 1 << u) != 0) {
            keep(u, n);
            REDRAWN_BY_UNIT[u]++;
            partialUnitsRedrawn++;
         }
      }
   }

   private static void keep(int s, int n) {
      if (MASK[s] == null || MASK[s].length < n) {
         MASK[s] = new long[Math.max(n, 1)];
      }
      System.arraycopy(NEW_MASK[s], 0, MASK[s], 0, n);
      HASH[s] = HASHER[s].hash();
      ELEMENTS[s] = HASHER[s].elements();
   }

   static boolean inLayer(int s, int layerId) {
      return s >= HudUnits.UNIT_COUNT ? s == restSlot(layerId) : HudUnits.LAYER[s] == layerId;
   }

   static void invalidate(int layerId) {
      GEOMETRY[layerId] = -1;
   }

   static void invalidateAll() {
      java.util.Arrays.fill(GEOMETRY, -1);
   }

   static void resetCounters() {
      partialCaptures = 0L;
      partialUnchanged = 0L;
      partialUnitsRedrawn = 0L;
      partialTilesCleared = 0L;
      fallbackOverlap = 0L;
      fallbackGrew = 0L;
      fallbackOther = 0L;
      fullCaptures = 0L;
      java.util.Arrays.fill(REDRAWN_BY_UNIT, 0L);
   }

   public static String line() {
      return String.format(java.util.Locale.ROOT,
         "Partial HUD %d (same %d) units %d tiles %d | full %d | fallback overlap %d grew %d other %d",
         partialCaptures, partialUnchanged, partialUnitsRedrawn, partialTilesCleared, fullCaptures, fallbackOverlap, fallbackGrew,
         fallbackOther);
   }

   public static String json() {
      StringBuilder sb = new StringBuilder(256);
      sb.append("{\"partialCaptures\": ").append(partialCaptures)
         .append(", \"partialUnchanged\": ").append(partialUnchanged)
         .append(", \"partialUnitsRedrawn\": ").append(partialUnitsRedrawn)
         .append(", \"partialTilesCleared\": ").append(partialTilesCleared)
         .append(", \"fullCaptures\": ").append(fullCaptures)
         .append(", \"fallbackOverlap\": ").append(fallbackOverlap)
         .append(", \"fallbackGrew\": ").append(fallbackGrew)
         .append(", \"fallbackOther\": ").append(fallbackOther)
         .append(", \"redrawnByUnit\": {");
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         if (u > 0) {
            sb.append(", ");
         }
         sb.append('"').append(HudUnits.NAMES[u]).append("\": ").append(REDRAWN_BY_UNIT[u]);
      }
      return sb.append("}}").toString();
   }
}
