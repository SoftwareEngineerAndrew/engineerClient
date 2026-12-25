package io.github.aeterna.mixin;

import io.github.aeterna.SignTextMemo;
import net.minecraft.world.level.block.entity.SignText;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// P26 (SignTextMemo): MoreCulling's per-sign-per-frame emptiness check answered from the SignText. Applied only with MoreCulling
// (AeternaMixinPlugin). 1.9.2 javap: cullSignText(BlockPos, BlockState, boolean, SignText) @10 invokestatic isSignTextEmpty, its
// only call there. require = 0: another MoreCulling version without that call leaves MoreCulling untouched (overlay hits/misses 0).
@Pseudo
@Mixin(targets = "ca.fxco.moreculling.utils.CullingUtils", remap = false)
abstract class MoreCullingSignEmptyMixin {
   @Shadow(remap = false)
   public static boolean isSignTextEmpty(SignText text) {
      throw new AssertionError();
   }

   @Redirect(method = "cullSignText", at = @At(value = "INVOKE",
      target = "Lca/fxco/moreculling/utils/CullingUtils;isSignTextEmpty(Lnet/minecraft/world/level/block/entity/SignText;)Z"), require = 0, remap = false)
   private static boolean aeterna$memoEmpty(SignText text) {
      if (!SignTextMemo.enabled || text == null) {
         return isSignTextEmpty(text);
      }
      SignTextMemo.Holder h = (SignTextMemo.Holder)text;
      int epoch = SignTextMemo.epoch();
      if (h.aeterna$signEmptyEpoch() == epoch) {
         SignTextMemo.hits++;
         return h.aeterna$signEmpty();
      }
      boolean empty = isSignTextEmpty(text);
      h.aeterna$setSignEmpty(epoch, empty);
      SignTextMemo.misses++;
      return empty;
   }
}
