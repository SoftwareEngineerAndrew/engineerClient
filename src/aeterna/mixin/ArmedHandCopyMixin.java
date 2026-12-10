package io.github.aeterna.mixin;

import io.github.aeterna.EquipmentCopies;
import net.minecraft.client.renderer.entity.state.ArmedEntityRenderState;
import net.minecraft.client.renderer.item.ItemModelResolver;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Both held-item copies of every armed state extract (26.3: ordinal 0 = left hand, 1 = right hand) and the per-state copy memo
// (ArmedEntityRenderState is HumanoidRenderState's superclass: one memo covers hands and armor). See EquipmentCopies.
@Mixin(ArmedEntityRenderState.class)
abstract class ArmedHandCopyMixin implements EquipmentCopies.Holder {
   @Unique
   private EquipmentCopies.@Nullable Memo aeterna$copyMemo;

   @Override
   public EquipmentCopies.@Nullable Memo aeterna$copyMemo() {
      return this.aeterna$copyMemo;
   }

   @Override
   public void aeterna$setCopyMemo(EquipmentCopies.Memo memo) {
      this.aeterna$copyMemo = memo;
   }

   @Redirect(
      method = "extractArmedEntityRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;copy()Lnet/minecraft/world/item/ItemStack;", ordinal = 0),
      require = 0
   )
   private static ItemStack aeterna$leftHandCopy(ItemStack live, LivingEntity entity, ArmedEntityRenderState state, ItemModelResolver resolver, float partialTick) {
      return EquipmentCopies.copy(state, EquipmentCopies.LEFT_HAND, live);
   }

   @Redirect(
      method = "extractArmedEntityRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/item/ItemStack;copy()Lnet/minecraft/world/item/ItemStack;", ordinal = 1),
      require = 0
   )
   private static ItemStack aeterna$rightHandCopy(ItemStack live, LivingEntity entity, ArmedEntityRenderState state, ItemModelResolver resolver, float partialTick) {
      return EquipmentCopies.copy(state, EquipmentCopies.RIGHT_HAND, live);
   }
}
