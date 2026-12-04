package io.github.aeterna.mixin;

import io.github.aeterna.FastHashHolder;
import net.minecraft.client.model.Model;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

@Mixin(Model.class)
abstract class ModelHashMixin implements FastHashHolder {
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
