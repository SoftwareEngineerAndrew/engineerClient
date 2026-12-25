package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.CacheHolder;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityRendererMixin {
   @Inject(method = "isEntityUpsideDown", at = @At("HEAD"), cancellable = true)
   private static void aeterna$cacheUpsideDownHead(LivingEntity entity, CallbackInfoReturnable<Boolean> cir) {
      if (!Aeterna.enabled || !(entity instanceof CacheHolder holder)) {
         return;
      }
      if (holder.aeterna$upsideDownKnown()) {
         cir.setReturnValue(holder.aeterna$upsideDown());
      }
   }

   @Inject(method = "isEntityUpsideDown", at = @At("RETURN"))
   private static void aeterna$cacheUpsideDownReturn(LivingEntity entity, CallbackInfoReturnable<Boolean> cir) {
      if (!Aeterna.enabled || !(entity instanceof CacheHolder holder)) {
         return;
      }
      if (!holder.aeterna$upsideDownKnown()) {
         holder.aeterna$setUpsideDown(cir.getReturnValueZ());
      }
   }
}
