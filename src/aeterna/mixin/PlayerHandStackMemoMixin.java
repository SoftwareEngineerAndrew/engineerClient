package io.github.aeterna.mixin;

import io.github.aeterna.HandStackMemo;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;

// P64 (HandStackMemo): Player.tick's hand-swap check answered from the last compare when neither stack changed. @WrapOperation (once
// per player tick, not a per-frame path): other mods' hooks on this call still chain; on a miss they run through original.call.
@Mixin(Player.class)
abstract class PlayerHandStackMemoMixin {
   @Unique
   private ItemStack aeterna$memoLast;

   @Unique
   private ItemStack aeterna$memoHand;

   @Unique
   private int aeterna$memoLastCount;

   @Unique
   private int aeterna$memoHandCount;

   @Unique
   private int aeterna$memoLastWrites;

   @Unique
   private int aeterna$memoHandWrites;

   @Unique
   private boolean aeterna$memoResult;

   @WrapOperation(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;matches(Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemStack;)Z"))
   private boolean aeterna$handMatches(ItemStack last, ItemStack hand, Operation<Boolean> original) {
      if (!HandStackMemo.enabled) {
         return original.call(last, hand);
      }
      int lc = last.getCount();
      int hc = hand.getCount();
      int lw = io.github.aeterna.ItemRoots.componentVersion(last);
      int hw = io.github.aeterna.ItemRoots.componentVersion(hand);
      if (last == this.aeterna$memoLast && hand == this.aeterna$memoHand && lc == this.aeterna$memoLastCount && hc == this.aeterna$memoHandCount
         && lw == this.aeterna$memoLastWrites && hw == this.aeterna$memoHandWrites) {
         HandStackMemo.hits++;
         return this.aeterna$memoResult;
      }
      boolean r = original.call(last, hand);
      this.aeterna$memoLast = last;
      this.aeterna$memoHand = hand;
      this.aeterna$memoLastCount = lc;
      this.aeterna$memoHandCount = hc;
      this.aeterna$memoLastWrites = lw;
      this.aeterna$memoHandWrites = hw;
      this.aeterna$memoResult = r;
      HandStackMemo.misses++;
      return r;
   }
}
