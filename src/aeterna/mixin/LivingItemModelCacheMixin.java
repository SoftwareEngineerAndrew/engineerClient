package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.ItemAppearanceCache;
import io.github.aeterna.ItemModelMemo;
import io.github.aeterna.RenderStateCache;
import net.minecraft.client.renderer.entity.LivingEntityRenderer;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Worn head item (non-armor, non-skull) resolution on live entity states; see ItemAppearanceCache.
@Mixin(LivingEntityRenderer.class)
abstract class LivingItemModelCacheMixin {
   @WrapOperation(
      method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/item/ItemModelResolver;updateForLiving(Lnet/minecraft/client/renderer/item/ItemStackRenderState;Lnet/minecraft/world/item/ItemStack;Lnet/minecraft/world/item/ItemDisplayContext;Lnet/minecraft/world/entity/LivingEntity;)V"
      )
   )
   private void aeterna$changeCachedHeadItem(
      ItemModelResolver resolver, ItemStackRenderState out, ItemStack item, ItemDisplayContext context, LivingEntity entity, Operation<Void> original
   ) {
      if (!RenderStateCache.appearanceCaching()) {
         ItemModelMemo.bypass(out);
         original.call(resolver, out, item, context, entity);
         return;
      }
      if (!ItemAppearanceCache.tryReuse(out, item, context)) {
         // dynamic trees (bow pull, compass, using_item...): evaluate only the decision properties, reuse the leaf when unchanged
         if (!ItemModelMemo.update(resolver, out, item, context, entity)) {
            original.call(resolver, out, item, context, entity);
         }
         ItemAppearanceCache.record(resolver, out, item, context, entity);
      }
   }
}
