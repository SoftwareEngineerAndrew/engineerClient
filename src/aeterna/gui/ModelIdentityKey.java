package io.github.aeterna.gui;

import net.minecraft.client.renderer.item.ItemStackRenderState;
import org.jspecify.annotations.Nullable;

/**
 * Reusable render state that keeps only a hash of the model identity elements (what TrackingItemStackRenderState lists for the
 * GUI item atlas). TrackingItemStackRenderState can't be reused: ItemStackRenderState.clear() doesn't reset its list, so every
 * resolve appends to the previous ones.
 */
public final class ModelIdentityKey extends ItemStackRenderState {
   private static final long SEED = 0x9E3779B97F4A7C15L;
   private long hash = SEED;
   private int elements;

   @Override
   public void clear() {
      super.clear();
      this.hash = SEED;
      this.elements = 0;
   }

   @Override
   public void appendModelIdentityElement(@Nullable Object element) {
      this.hash = HudKeys.mix(this.hash, element == null ? 0 : element.hashCode());
      this.elements++;
   }

   public long identityHash() {
      return HudKeys.mix(this.hash, this.elements);
   }

   public int elements() {
      return this.elements;
   }
}
