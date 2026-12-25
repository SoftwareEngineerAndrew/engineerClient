package io.github.aeterna.mixin;

import io.github.aeterna.culling.CullHeadMemo;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// Q07 storage only (CullHeadMemo): the head stack the culling box last asked about and whether it was a dragon head.
@Mixin(LivingEntity.class)
abstract class LivingEntityCullHeadMemoMixin implements CullHeadMemo.Holder {
   @Unique
   private ItemStack aeterna$cullHead;
   @Unique
   private boolean aeterna$cullDragon;

   @Override
   public ItemStack aeterna$cullHead() {
      return aeterna$cullHead;
   }

   @Override
   public boolean aeterna$cullDragon() {
      return aeterna$cullDragon;
   }

   @Override
   public void aeterna$cullRemember(ItemStack head, boolean dragon) {
      aeterna$cullHead = head;
      aeterna$cullDragon = dragon;
   }
}
