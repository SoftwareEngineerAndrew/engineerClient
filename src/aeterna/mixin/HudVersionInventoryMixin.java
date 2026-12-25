package io.github.aeterna.mixin;

import io.github.aeterna.gui.HudVersions;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Hotbar layer version: every slot write (server set-slot/content packets go through Slot.set -> Inventory.setItem, local
// clicks too) and every selected-slot change (held-slot packet, scroll, number keys). Event-rate, not per frame.
// 26.3 targets verified with javap: public void setItem(int, ItemStack); public void setSelectedSlot(int).
@Mixin(Inventory.class)
abstract class HudVersionInventoryMixin {
   @Inject(method = "setItem(ILnet/minecraft/world/item/ItemStack;)V", at = @At("RETURN"))
   private void aeterna$hotbarSlotWritten(int slot, ItemStack stack, CallbackInfo ci) {
      HudVersions.bumpHotbar();
   }

   @Inject(method = "setSelectedSlot(I)V", at = @At("RETURN"))
   private void aeterna$hotbarSelected(int slot, CallbackInfo ci) {
      HudVersions.bumpHotbar();
   }
}
