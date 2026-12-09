package io.github.aeterna.gui;

import java.util.Arrays;

/**
 * Tile occupancy of a retained HUD capture: which TILE x TILE (GUI units) cells hold any accepted element (its bounds padded
 * by 1, like the old bounding box). The blit of a layer then covers only those cells, emitted as rectangles of merged row
 * runs (same texture + pipeline = still one draw), instead of one bounding box that spans scattered widgets (often near
 * full screen: a premultiplied blend over every pixel in between).
 *
 * Grid geometry is fixed per capture by configure() (GUI size + tile size from Tunables.hudBlitTilePx / GUI scale); the
 * mask is a row-major long[] of `words` longs per row. Pure helpers here; GuiRenderStateFlagMixin marks the capture state's
 * mask as elements are accepted (zero-alloc), RetainedHudCache copies it per layer and builds the run rectangles.
 */
public final class GuiTileMask {
   private GuiTileMask() {}

   // A/B: false = one tight bounding-box blit per layer (old)
   public static volatile boolean enabled = true;

   // current capture geometry (render thread)
   public static int tile = 8;
   public static int cols;
   public static int rows;
   public static int words;

   // --- counters: pixels the layer blits cover with tiles vs with the old bounding box (per blit-state rebuild, summed
   // per layer draw by RetainedHudCache)
   public static long tilePixelsDrawn;
   public static long bboxPixelsDrawn;
   public static long rectsDrawn;
   public static long layerBlitsTiled;
   public static long layerBlitsBbox;
   public static long maskRebuilds;

   // Tile edge in GUI units for a tile edge of tilePx screen pixels at this GUI scale (>= 1).
   public static int tileFor(int tilePx, double guiScale) {
      int t = (int)Math.floor(tilePx / Math.max(1.0, guiScale));
      return Math.max(1, t);
   }

   public static void configure(int guiW, int guiH, int tileGui) {
      tile = Math.max(1, tileGui);
      cols = Math.max(1, (guiW + tile - 1) / tile);
      rows = Math.max(1, (guiH + tile - 1) / tile);
      words = (cols + 63) >>> 6;
   }

   public static int length() {
      return rows * words;
   }

   // Marks the cells under GUI rect [l, r) x [t, b) padded by 1 (the bounding box's padding). Out-of-grid parts are clipped.
   public static void mark(long[] mask, int tileSize, int nCols, int nRows, int nWords, int l, int t, int r, int b) {
      int x0 = Math.floorDiv(l - 1, tileSize);
      int x1 = Math.floorDiv(r, tileSize);
      int y0 = Math.floorDiv(t - 1, tileSize);
      int y1 = Math.floorDiv(b, tileSize);
      if (x0 < 0) {
         x0 = 0;
      }
      if (y0 < 0) {
         y0 = 0;
      }
      if (x1 >= nCols) {
         x1 = nCols - 1;
      }
      if (y1 >= nRows) {
         y1 = nRows - 1;
      }
      if (x0 > x1 || y0 > y1) {
         return;
      }
      for (int y = y0; y <= y1; y++) {
         int base = y * nWords;
         for (int w = x0 >>> 6; w <= x1 >>> 6; w++) {
            int lo = Math.max(x0, w << 6) - (w << 6);
            int hi = Math.min(x1, (w << 6) + 63) - (w << 6);
            long bits = (hi == 63 ? -1L : (1L << (hi + 1)) - 1L) & (-1L << lo);
            mask[base + w] |= bits;
         }
      }
   }

   public static boolean get(long[] mask, int nWords, int col, int row) {
      return (mask[row * nWords + (col >>> 6)] & (1L << (col & 63))) != 0L;
   }

   /**
    * Merged rectangles (in tile units) covering exactly the set cells: maximal runs per row, a run identical to an open run
    * of the previous row extends it downward. out holds 4 ints per rect (c0, r0, c1, r1 inclusive); returns the rect count.
    * out must hold 4 * (rows * (cols / 2 + 1)) ints at most (every other cell set).
    */
   public static int runs(long[] mask, int nCols, int nRows, int nWords, int[] out, int[] open) {
      int n = 0;
      // open[k*2] = index into out of a rect still extendable from the previous row, open count tracked in openN
      int openN = 0;
      int prevOpenN;
      int[] scratch = open;
      for (int y = 0; y < nRows; y++) {
         prevOpenN = openN;
         int newOpenStart = prevOpenN; // new open list written after the old one, compacted at row end
         int newOpenN = 0;
         int x = 0;
         while (x < nCols) {
            if (!get(mask, nWords, x, y)) {
               x++;
               continue;
            }
            int c0 = x;
            while (x < nCols && get(mask, nWords, x, y)) {
               x++;
            }
            int c1 = x - 1;
            int ext = -1;
            for (int k = 0; k < prevOpenN; k++) {
               int ri = scratch[k];
               if (ri >= 0 && out[ri] == c0 && out[ri + 2] == c1 && out[ri + 3] == y - 1) {
                  ext = ri;
                  scratch[k] = -1;
                  break;
               }
            }
            if (ext >= 0) {
               out[ext + 3] = y;
               scratch[newOpenStart + newOpenN++] = ext;
            } else {
               int ri = n * 4;
               out[ri] = c0;
               out[ri + 1] = y;
               out[ri + 2] = c1;
               out[ri + 3] = y;
               n++;
               scratch[newOpenStart + newOpenN++] = ri;
            }
         }
         System.arraycopy(scratch, newOpenStart, scratch, 0, newOpenN);
         openN = newOpenN;
      }
      return n;
   }

   public static int maxRects(int nCols, int nRows) {
      return nRows * (nCols / 2 + 1);
   }

   // HUD Engine HUD / prof: share of the old bbox blit area the tile blits cover (GUI units squared, summed per layer draw)
   public static String describe() {
      long bbox = bboxPixelsDrawn;
      double pct = bbox > 0L ? 100.0 * (double)tilePixelsDrawn / (double)bbox : 100.0;
      return String.format(java.util.Locale.ROOT, "tiles %s %dgu (%dx%d) | blit area %.1f%% of bbox | rects %d | tiled %d bbox %d | masks %d",
         enabled ? "on" : "off", tile, cols, rows, pct, rectsDrawn, layerBlitsTiled, layerBlitsBbox, maskRebuilds);
   }

   public static String json() {
      return String.format(java.util.Locale.ROOT,
         "{\"enabled\": %b, \"tileGui\": %d, \"cols\": %d, \"rows\": %d, \"tileArea\": %d, \"bboxArea\": %d, \"rects\": %d, \"layerBlitsTiled\": %d, \"layerBlitsBbox\": %d, \"maskRebuilds\": %d}",
         enabled, tile, cols, rows, tilePixelsDrawn, bboxPixelsDrawn, rectsDrawn, layerBlitsTiled, layerBlitsBbox, maskRebuilds);
   }

   public static void resetCounters() {
      tilePixelsDrawn = 0L;
      bboxPixelsDrawn = 0L;
      rectsDrawn = 0L;
      layerBlitsTiled = 0L;
      layerBlitsBbox = 0L;
      maskRebuilds = 0L;
   }

   public static void clear(long[] mask, int len) {
      Arrays.fill(mask, 0, Math.min(len, mask.length), 0L);
   }
}
