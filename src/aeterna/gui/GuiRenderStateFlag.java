package io.github.aeterna.gui;

import org.jspecify.annotations.Nullable;

/**
 * Tracks whether any GUI elements were accepted into a GuiRenderState since the last reset, the tight axis-aligned
 * GUI-coordinate bounding box when all elements are bounded, and (only on states that opted in via
 * {@link #aeterna$setContentHashing}) a running content hash of everything queued (GuiContentHasher).
 */
public interface GuiRenderStateFlag {
   boolean aeterna$hasSubmittedElements();

   // add* calls whose findAppropriateNode return was never seen (another mod rerouted them): > 0 = tripwire
   int aeterna$unhookedAdds();

   boolean aeterna$hasTightBounds();

   int aeterna$minX();

   int aeterna$minY();

   int aeterna$maxX();

   int aeterna$maxY();

   // on: hash every element accepted from now until the next reset or until switched off (restarted by each reset)
   void aeterna$setContentHashing(boolean on);

   @Nullable GuiContentHasher aeterna$contentHasher();

   // Tile occupancy of everything accepted since the last reset (GuiTileMask; only on states that opted into hashing):
   // null when nothing was marked. Geometry (tile size in GUI units, cols, rows, longs per row) fixed at the last reset.
   long @Nullable [] aeterna$tileMask();

   int aeterna$tileSize();

   int aeterna$tileCols();

   int aeterna$tileRows();

   int aeterna$tileWords();

   // blurBeforeThisStratum was called since the last reset (GuiRenderer then clears the target's depth texture)
   boolean aeterna$blurRequested();
}
