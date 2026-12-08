package com.engineerclient.mixin;
import com.adm.features.impl.dungeon.puzzlesolvers.PuzzleArrows; import com.engineerclient.adr.ADR; import com.engineerclient.dungeon.Dungeonbreaker; import com.engineerclient.misc.DropAnimation;
import com.engineerclient.p3sim.SimItems; import com.engineerclient.skyblock.*; import com.engineerclient.waypoints.BrWaypoints2; import com.llamalad7.mixinextras.injector.wrapoperation.*;
import com.llamalad7.mixinextras.sugar.Local; import net.minecraft.client.multiplayer.MultiPlayerGameMode; import net.minecraft.client.player.LocalPlayer; import net.minecraft.core.*;
import net.minecraft.world.InteractionHand; import net.minecraft.world.entity.player.Player; import net.minecraft.world.inventory.ContainerInput; import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.SwingAnimation; import net.minecraft.world.phys.BlockHitResult; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(MultiPlayerGameMode.class)
public class MultiPlayerGameModeMixin {
@Shadow private int destroyDelay; @Inject(method = "dropItem", at = @At("HEAD"), cancellable = true)
private void ec$dropHead(LocalPlayer player, boolean fullStack, CallbackInfo ci) { if (SimItems.clientDrop(fullStack) || BrWaypoints2.onDrop() || ItemProtection.blocksDrop(player)) ci.cancel(); }
@Inject(method = "dropItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientPacketListener;send(Lnet/minecraft/network/protocol/Packet;)V"))
private void ec$rememberDrop(LocalPlayer player, boolean fullStack, CallbackInfo ci, @Local(name = "prediction") ItemStack prediction) { if (DropAnimation.shouldProceed()) DropAnimation.setDroppedData(prediction, player.getInventory().getSelectedSlot()); }
@WrapOperation(method = "dropItem", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/player/LocalPlayer;swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z"))
private boolean ec$noDropSwing(LocalPlayer player, InteractionHand hand, SwingAnimation animation, boolean flag, Operation<Boolean> original) { return DropAnimation.shouldProceed() || original.call(player, hand, animation, flag); }
@Inject(method = "continueDestroyBlock", at = @At("HEAD"), cancellable = true)
private void ec$instantBreak(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) { if (Dungeonbreaker.blocksBreak(pos)) { cir.setReturnValue(false); return; } if (destroyDelay > 0 && Dungeonbreaker.zeroPing()) destroyDelay = 0; }
@Inject(method = "startDestroyBlock", at = @At("HEAD"), cancellable = true)
private void ec$startDestroy(BlockPos pos, Direction direction, CallbackInfoReturnable<Boolean> cir) { if (Dungeonbreaker.blocksBreak(pos) || SimItems.clientHitBlock(pos, direction)) cir.setReturnValue(false); }
@Inject(method = "handleContainerInput", at = @At("HEAD")) private void ec$recordSlotClick(int containerId, int slot, int button, ContainerInput input, Player player, CallbackInfo ci) { ADR.INSTANCE.onSlotClick(slot, button, input.name()); }
@Inject(method = "handleContainerInput", at = @At("HEAD"), cancellable = true)
private void ec$pmClick(int containerId, int slot, int button, ContainerInput input, Player player, CallbackInfo ci) { if (PingMenus.onClick(containerId, slot, button, input)) ci.cancel(); }
@Inject(method = "handleContainerInput", at = @At("TAIL")) private void ec$pmAfterClick(int containerId, int slot, int button, ContainerInput input, Player player, CallbackInfo ci) { PingMenus.afterClick(); }
@Inject(method = "useItemOn", at = @At("HEAD")) private void ec$recordBlockUse(LocalPlayer player, InteractionHand hand, BlockHitResult hit, CallbackInfoReturnable<?> cir) { ADR.INSTANCE.onBlockUse(hit.getBlockPos()); }
@Inject(method = "releaseUsingItem", at = @At("HEAD"), cancellable = true) private void ec$puzzleRelease(Player player, CallbackInfo ci) { if (PuzzleArrows.blocksRelease()) ci.cancel(); } }
