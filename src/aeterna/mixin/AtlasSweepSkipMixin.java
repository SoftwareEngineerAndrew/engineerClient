package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import io.github.aeterna.AtlasSweepSkip;
import java.util.function.BiPredicate;
import net.minecraft.client.gui.render.DynamicAtlasAllocator;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// P65 (AtlasSweepSkip): endFrame's discard sweep runs only when a getOrAllocate(key, true) came since the last one. Zero-alloc:
// the discard argument is read (and returned unchanged) at getOrAllocate's head; endFrame's freeSlotIf call is wrapped, so other
// mods' endFrame hooks still run. Render thread only.
@Mixin(DynamicAtlasAllocator.class)
abstract class AtlasSweepSkipMixin {
   @Unique
   private boolean aeterna$discardPending;

   @ModifyVariable(method = "getOrAllocate", at = @At("HEAD"), argsOnly = true, ordinal = 0)
   private boolean aeterna$noteDiscard(boolean discardAfterFrame) {
      if (discardAfterFrame) {
         aeterna$discardPending = true;
         AtlasSweepSkip.discardRequests++;
      }
      return discardAfterFrame;
   }

   @WrapWithCondition(
      method = "endFrame",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/render/DynamicAtlasAllocator;freeSlotIf(Ljava/util/function/BiPredicate;)V")
   )
   private boolean aeterna$sweepIfPending(DynamicAtlasAllocator<?> self, BiPredicate<?, ?> predicate) {
      if (AtlasSweepSkip.enabled && !aeterna$discardPending) {
         AtlasSweepSkip.skipped++;
         return false;
      }
      aeterna$discardPending = false;
      AtlasSweepSkip.swept++;
      return true;
   }
}
