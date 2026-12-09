package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.RenderStateCache;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Vanilla copies all 4 armor stacks every extract; on a live refresh the previous copy is kept while it still matches.
@Mixin(HumanoidMobRenderer.class)
abstract class HumanoidEquipmentCacheMixin {
   @WrapOperation(
      method = "extractHumanoidRenderState",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/HumanoidMobRenderer;getEquipmentIfRenderable(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/world/entity/EquipmentSlot;)Lnet/minecraft/world/item/ItemStack;"
      )
   )
   private static ItemStack aeterna$reuseEquipmentCopy(
      LivingEntity entity, EquipmentSlot slot, Operation<ItemStack> original, @Local(argsOnly = true) HumanoidRenderState state
   ) {
      if (!RenderStateCache.refreshingLive()) {
         return original.call(entity, slot);
      }
      ItemStack previous = switch (slot) {
         case HEAD -> state.headEquipment;
         case CHEST -> state.chestEquipment;
         case LEGS -> state.legsEquipment;
         case FEET -> state.feetEquipment;
         default -> ItemStack.EMPTY;
      };
      ItemStack reused = RenderStateCache.reusableEquipment(entity, slot, previous);
      return reused != null ? reused : original.call(entity, slot);
   }
}
