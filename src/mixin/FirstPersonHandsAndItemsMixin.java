package com.engineerclient.mixin;
import com.engineerclient.misc.DropAnimation; import com.engineerclient.render.ItemAnimations; import com.llamalad7.mixinextras.injector.*; import com.llamalad7.mixinextras.sugar.Local;
import net.minecraft.client.player.FirstPersonHandsAndItems; import net.minecraft.client.player.LocalPlayer; import net.minecraft.world.item.*; import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(FirstPersonHandsAndItems.class)
public abstract class FirstPersonHandsAndItemsMixin {
@Shadow private ItemStack mainHandItem; @Shadow private float mainHandHeight; @Inject(method = "tick", at = @At("HEAD")) private void ec$dropTick(CallbackInfo ci) { DropAnimation.tick(); }
@Inject(method = "tick", at = @At(value = "INVOKE_ASSIGN", target = "Lnet/minecraft/client/player/LocalPlayer;getMainHandItem()Lnet/minecraft/world/item/ItemStack;"))
private void ec$dropChanged(CallbackInfo ci, @Local LocalPlayer player, @Local ItemStack held) {
if (!DropAnimation.shouldProceed() || held.getItem() == Items.AIR) return;
ItemStack dropped = DropAnimation.getDroppedItem();
if (dropped != null && (dropped.getItem() != held.getItem() || DropAnimation.getSelectedSlot() != player.getInventory().getSelectedSlot())) { DropAnimation.clearData(); }
}
@Inject(method = "tick", at = @At("TAIL"))
private void ec$keepRaised(CallbackInfo ci) { if (!DropAnimation.shouldProceed()) return; ItemStack dropped = DropAnimation.getDroppedItem(); if (dropped == null || dropped.getItem() == Items.AIR) return; mainHandItem = dropped; mainHandHeight = 1; }
@ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getMainHandItem()Lnet/minecraft/world/item/ItemStack;"))
private ItemStack ec$advanceSwing(ItemStack held) { ItemAnimations.tick(); return held; }
@ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;getItemSwapScale(F)F")) private float ec$swapScale(float scale) { return ItemAnimations.keepsHeight() ? 1f : scale; }
@ModifyReturnValue(method = "shouldInstantlyReplaceVisibleItem", at = @At("RETURN")) private boolean ec$instantSwap(boolean instant) { return instant || ItemAnimations.instantSwap(); } }
