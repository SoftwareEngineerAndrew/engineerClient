package io.github.aeterna.mixin;
import io.github.aeterna.*; import net.minecraft.client.renderer.entity.LivingEntityRenderer; import net.minecraft.world.entity.LivingEntity; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LivingEntityRenderer.class)
abstract class LivingEntityRendererMixin {
   @Inject(method = "isEntityUpsideDown", at = @At("HEAD"), cancellable = true)
   private static void aeterna$cacheUpsideDownHead(LivingEntity e, CallbackInfoReturnable<Boolean> cir) {
      if (Aeterna.enabled && e instanceof CacheHolder h && h.aeterna$upsideDownKnown()) cir.setReturnValue(h.aeterna$upsideDown());
   }

   @Inject(method = "isEntityUpsideDown", at = @At("RETURN"))
   private static void aeterna$cacheUpsideDownReturn(LivingEntity e, CallbackInfoReturnable<Boolean> cir) {
      if (Aeterna.enabled && e instanceof CacheHolder h && !h.aeterna$upsideDownKnown()) h.aeterna$setUpsideDown(cir.getReturnValueZ());
   }
}
