package com.engineerclient.mixin;
import com.adm.features.impl.dungeon.LeapMenu; import com.adm.features.impl.render.Camera; import com.engineerclient.skyblock.ItemTweaks; import com.engineerclient.waypoints.BrWaypoints2;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition; import com.llamalad7.mixinextras.injector.wrapoperation.*; import net.minecraft.client.MouseHandler; import net.minecraft.world.entity.player.Inventory;
import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(MouseHandler.class)
public abstract class MouseHandlerMixin {
@WrapWithCondition(method = "onScroll(JDD)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Inventory;setSelectedSlot(I)V")) private boolean ec$wheelSelects(Inventory inventory, int slot) { return !ItemTweaks.lockHotbarWheel(); }
@WrapOperation(method = "onScroll", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Inventory;setSelectedSlot(I)V"))
private void ec$leapScroll(Inventory inventory, int slot, Operation<Void> original) { if (!LeapMenu.locked()) original.call(inventory, slot); }
@Inject(method = "onScroll(JDD)V", at = @At("HEAD"), cancellable = true) private void ec$wandScroll(long window, double xOffset, double yOffset, CallbackInfo ci) { if (BrWaypoints2.onScroll(yOffset)) ci.cancel(); }
@Inject(method = "onScroll(JDD)V", at = @At("HEAD"), cancellable = true) private void ec$zoomScroll(long window, double xOffset, double yOffset, CallbackInfo ci) { if (Camera.onZoomScroll(yOffset)) ci.cancel(); } }
