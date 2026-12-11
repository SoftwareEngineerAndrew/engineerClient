package io.github.aeterna.mixin;

import io.github.aeterna.SignTextMemo;
import net.minecraft.world.level.block.entity.SignText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// P26: per-SignText storage for SignTextMemo (MoreCulling's emptiness answer under the resource-reload epoch)
@Mixin(SignText.class)
abstract class SignTextEmptyMemoMixin implements SignTextMemo.Holder {
   @Unique
   private int aeterna$emptyEpoch;
   @Unique
   private boolean aeterna$empty;

   @Override
   public int aeterna$signEmptyEpoch() {
      return this.aeterna$emptyEpoch;
   }

   @Override
   public boolean aeterna$signEmpty() {
      return this.aeterna$empty;
   }

   @Override
   public void aeterna$setSignEmpty(int epoch, boolean empty) {
      this.aeterna$empty = empty;
      this.aeterna$emptyEpoch = epoch;
   }
}
