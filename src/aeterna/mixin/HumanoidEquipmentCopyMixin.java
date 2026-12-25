package io.github.aeterna.mixin;

import io.github.aeterna.EquipmentCopies;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.client.renderer.entity.state.HumanoidRenderState;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.Redirect;

// The four worn-armor copies of every humanoid / armor stand extract (EquipmentCopies). Only vanilla's copy() call is replaced:
// getItemBySlot and shouldRender (Fabric API wraps it) run untouched. Redirect, not a wrapper: a wrapped call boxes its arguments
// per call. require = 0: a conflicting redirect from another mod leaves vanilla's copy (prof liveState.equipCopies stays 0).
@Mixin(HumanoidMobRenderer.class)
abstract class HumanoidEquipmentCopyMixin {
   @ModifyVariable(method = "extractHumanoidRenderState", at = @At("HEAD"), argsOnly = true, require = 0)
   private static HumanoidRenderState aeterna$equipmentState(HumanoidRenderState state) {
      EquipmentCopies.extractingHumanoid = state;
      return state;
   }

   @Redirect(
      method = "getEquipmentIfRenderable",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;copy()Lnet/minecraft/world/item/ItemStack;"),
      require = 0
   )
   private static ItemStack aeterna$equipmentCopy(ItemStack live, LivingEntity entity, EquipmentSlot slot) {
      return EquipmentCopies.copy(EquipmentCopies.extractingHumanoid, EquipmentCopies.armorSlot(slot), live);
   }
}
