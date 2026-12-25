package io.github.aeterna.gui;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.gui.GlyphSource;
import net.minecraft.client.gui.font.glyphs.BakedGlyph;
import net.minecraft.util.Mth;
import net.minecraft.util.RandomSource;
import org.jspecify.annotations.Nullable;

// Opt-in (visible change): vanilla's scramble picks from every same-width glyph incl. unifont (~57k) -> endless first-time
// bakes + atlas inserts (M7 boss bar). Printable ASCII bakes once. Wider than MAX_WIDTH falls back to vanilla's pick.
public final class ObfuscatedGlyphs {
   private static final int FIRST = 33;
   private static final int LAST = 126;
   private static final int MAX_WIDTH = 32;
   private static final Map<GlyphSource, int[][]> POOLS = new ConcurrentHashMap<>();

   private ObfuscatedGlyphs() {
   }

   public static void clear() {
      POOLS.clear();
   }

   public static @Nullable BakedGlyph pick(GlyphSource source, RandomSource random, int width) {
      if (width <= 0 || width > MAX_WIDTH) {
         return null;
      }
      int[][] pools = POOLS.get(source);
      if (pools == null) {
         pools = build(source);
         POOLS.put(source, pools);
      }
      int[] pool = pools[width];
      if (pool.length == 0) {
         return null;
      }
      BakedGlyph glyph = source.getGlyph(pool[random.nextInt(pool.length)]);
      if (Mth.ceil(glyph.info().getAdvance(false)) != width) {
         // font reloaded under the same source
         POOLS.remove(source);
         return null;
      }
      return glyph;
   }

   private static int[][] build(GlyphSource source) {
      int[] counts = new int[MAX_WIDTH + 1];
      int[] widths = new int[LAST + 1];
      // icon-only fonts: unmapped ASCII would draw the missing box
      BakedGlyph missing = source.getGlyph(0x10FFFD);
      for (int cp = FIRST; cp <= LAST; cp++) {
         BakedGlyph glyph = source.getGlyph(cp);
         if (glyph == missing) {
            continue;
         }
         int w = Mth.ceil(glyph.info().getAdvance(false));
         widths[cp] = w;
         if (w > 0 && w <= MAX_WIDTH) {
            counts[w]++;
         }
      }
      int[][] pools = new int[MAX_WIDTH + 1][];
      for (int w = 0; w <= MAX_WIDTH; w++) {
         pools[w] = new int[counts[w]];
         counts[w] = 0;
      }
      for (int cp = FIRST; cp <= LAST; cp++) {
         int w = widths[cp];
         if (w > 0 && w <= MAX_WIDTH) {
            pools[w][counts[w]++] = cp;
         }
      }
      return pools;
   }
}
