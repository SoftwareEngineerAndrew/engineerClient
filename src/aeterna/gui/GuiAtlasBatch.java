package io.github.aeterna.gui;

import net.minecraft.world.phys.AABB;

// Pending GuiItemAtlas slot draws for one frame. Vanilla draws each new/stale atlas slot with its own prepareFrame -> render
// pass (opening an inventory = dozens of passes and staged-buffer creates in one frame). The batch lets vanilla's real
// drawToSlot run (clear, pose, projection, lighting, item.submit: every other mod's hook on it, e.g. Polydium stripping the
// foil from baked cells, sees a normal call) and only defers its prepareFrame + render pass: the submit goes into one storage
// per lighting setup (flat / 3D), flushed with one prepare + one pass each after GuiRenderer's item loop.
public final class GuiAtlasBatch {
   // Largest vanilla container menu: 6-row chest (54) + player inventory (36). The atlas is never created smaller than
   // this, so opening the biggest menu never forces a re-create (and a full redraw) of the atlas.
   public static final int MIN_ATLAS_SLOTS = 6 * 9 + 36;

   public static final int GROUP_FLAT = 0;
   public static final int GROUP_3D = 1;

   public int count;
   public final int[] groupCount = new int[2];
   // glinted cells replayed in the group's pass (GuiGlintReplay), not in its storage
   public final int[] replayCount = new int[2];

   public void add(int group) {
      this.groupCount[group]++;
      this.count++;
   }

   public void addReplay(int group) {
      this.replayCount[group]++;
      this.count++;
   }

   public void reset() {
      this.count = 0;
      this.groupCount[GROUP_FLAT] = 0;
      this.groupCount[GROUP_3D] = 0;
      this.replayCount[GROUP_FLAT] = 0;
      this.replayCount[GROUP_3D] = 0;
   }

   /**
    * Can this item be drawn without vanilla's per-cell render-type scissor (enableScissorForRenderTypeDraws), i.e. is the
    * scissor provably a no-op? Model units: the atlas pose maps [-0.5, 0.5] to the slotPx-wide cell. Pixel centres outside
    * the cell lie at least half a pixel past its edge, so geometry reaching strictly less than half a pixel past the edge
    * cannot cover one (rasterisation samples pixel centres; the atlas has no MSAA). Derived, not tuned.
    * {@code allLayersHaveExtents} false = some layer reports no extents (bounds unknown) -> never provable.
    */
   public static boolean fitsCell(AABB box, int slotPx, boolean allLayersHaveExtents) {
      if (!allLayersHaveExtents || slotPx <= 0) {
         return false;
      }
      double lim = 0.5 + 0.5 / slotPx;
      return box.minX > -lim && box.maxX < lim && box.minY > -lim && box.maxY < lim;
   }

   public interface Holder {
      // draws every pending slot; called once per frame after GuiRenderer's item loop
      void aeterna$flushBatch();

      int aeterna$pendingCount();
   }
}
