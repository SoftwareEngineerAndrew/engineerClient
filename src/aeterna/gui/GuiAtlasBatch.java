package io.github.aeterna.gui;

import java.util.Arrays;
import net.minecraft.client.renderer.item.ItemStackRenderState;

// Pending GuiItemAtlas slot draws for one frame. Vanilla draws each new/stale atlas slot with its own submit ->
// prepareFrame -> render pass (opening an inventory = dozens of passes and staged-buffer creates in one frame); the batch
// draws them all after the frame's item loop with one prepare/render pass per lighting setup (flat / 3D).
public final class GuiAtlasBatch {
   // Largest vanilla container menu: 6-row chest (54) + player inventory (36). The atlas is never created smaller than
   // this, so opening the biggest menu never forces a re-create (and a full redraw) of the atlas.
   public static final int MIN_ATLAS_SLOTS = 6 * 9 + 36;

   public int count;
   public int[] x = new int[64];
   public int[] y = new int[64];
   public boolean[] clear = new boolean[64];
   public ItemStackRenderState[] items = new ItemStackRenderState[64];

   public void add(int slotX, int slotY, boolean clearFirst, ItemStackRenderState item) {
      if (this.count == this.x.length) {
         int n = this.count * 2;
         this.x = Arrays.copyOf(this.x, n);
         this.y = Arrays.copyOf(this.y, n);
         this.clear = Arrays.copyOf(this.clear, n);
         this.items = Arrays.copyOf(this.items, n);
      }
      this.x[this.count] = slotX;
      this.y[this.count] = slotY;
      this.clear[this.count] = clearFirst;
      this.items[this.count] = item;
      this.count++;
   }

   public void reset() {
      Arrays.fill(this.items, 0, this.count, null);
      this.count = 0;
   }

   public interface Holder {
      // draws every pending slot; called once per frame after GuiRenderer's item loop
      void aeterna$flushBatch();

      int aeterna$pendingCount();
   }
}
