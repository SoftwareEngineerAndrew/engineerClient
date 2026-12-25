package io.github.aeterna.mixin;

import io.github.aeterna.FastHashHolder;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(RenderType.class)
abstract class RenderTypeHashMixin implements FastHashHolder {
   @Unique
   private int aeterna$idHash;

   @Override
   public int aeterna$idHash() {
      int h = this.aeterna$idHash;
      if (h == 0) {
         h = System.identityHashCode(this);
         if (h == 0) {
            h = 1;
         }
         this.aeterna$idHash = h;
      }
      return h;
   }
}
