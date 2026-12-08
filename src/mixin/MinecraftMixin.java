package com.engineerclient.mixin;
import com.adm.features.impl.dungeon.LeapMenu; import com.adm.features.impl.dungeon.puzzlesolvers.*; import com.engineerclient.dungeon.Dungeonbreaker; import com.engineerclient.early.EarlyClick;
import com.engineerclient.misc.*; import com.engineerclient.p3sim.*; import com.engineerclient.practice.SimonSaysPractice; import com.engineerclient.terminals.TermOpenGuard; import com.engineerclient.visual.*;
import com.engineerclient.waypoints.BrWaypoints2; import com.llamalad7.mixinextras.injector.wrapoperation.*; import net.minecraft.client.Minecraft; import net.minecraft.client.gui.screens.*;
import net.minecraft.client.multiplayer.*; import net.minecraft.client.player.LocalPlayer; import net.minecraft.client.server.IntegratedServer; import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.player.Inventory; import net.minecraft.world.phys.*; import org.jetbrains.annotations.Nullable; import org.spongepowered.asm.mixin.*;
import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(Minecraft.class)
public abstract class MinecraftMixin {
@Shadow @Nullable private IntegratedServer singleplayerServer; @Shadow public int missTime; @Shadow @Nullable public HitResult hitResult; @Shadow @Nullable public LocalPlayer player;
@Shadow @Nullable public MultiPlayerGameMode gameMode; @Shadow @Nullable public ClientLevel level;
@Shadow public abstract void disconnect(Screen screen, boolean keepResourcePacks); @Inject(method = "disconnectWithSavingScreen()V", at = @At("HEAD"), cancellable = true)
private void ec$adsLeaving(CallbackInfo ci) { if (singleplayerServer == null || singleplayerServer != SimServer.INSTANCE.getServer()) return; disconnect(new GenericMessageScreen(Component.literal("Leaving ADS")), false); ci.cancel(); }
@Inject(method = "startAttack", at = @At("HEAD")) private void ec$leftClick(CallbackInfoReturnable<Boolean> cir) { Performance.addLeftClick(); }
@Inject(method = "startAttack()Z", at = @At("HEAD"), cancellable = true) private void ec$startAttackHead(CallbackInfoReturnable<Boolean> cir) {
if (BlockInstaclear.onAttack() || Dungeonbreaker.blocksAttack() || PuzzleArrows.blocksAttack() || SimonSaysPractice.onAttack() || BrWaypoints2.onAttack()) { cir.setReturnValue(false); return; }
if (missTime <= 0 && player != null && !player.isHandsBusy() && gameMode != null && !gameMode.isSpectator() && hitResult instanceof EntityHitResult ehr && TermOpenGuard.handleEntityClick(ehr.getEntity())) cir.setReturnValue(false);
}
@Inject(method = "startAttack", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/phys/HitResult;getType()Lnet/minecraft/world/phys/HitResult$Type;"))
private void ec$startAttackHit(CallbackInfoReturnable<Boolean> cir) { DropAnimation.clearData(); SimItems.clientLeftClick(); }
@Inject(method = "continueAttack(Z)V", at = @At("HEAD"), cancellable = true) private void ec$continueAttackHead(boolean attacking, CallbackInfo ci) {
if ((attacking && (BlockInstaclear.blocksContinueAttack() || Dungeonbreaker.blocksAttack())) || SimonSaysPractice.blocksContinueAttack() || BrWaypoints2.blocksContinueAttack()) ci.cancel();
}
@Inject(method = "startUseItem()V", at = @At("HEAD"), cancellable = true) private void ec$startUseItemHead(CallbackInfo ci) {
if (BlockInstaclear.onUse() || EarlyClick.onUse() || IceFillSolver.blocksEtherwarp() || PuzzleArrows.blocksUse() || SimonSaysPractice.onUse() || BrWaypoints2.onUse()) { ci.cancel(); return; }
if (gameMode == null || gameMode.isDestroying() || player == null || player.isHandsBusy() || level == null) return;
if (!(hitResult instanceof EntityHitResult ehr)) return;
Entity entity = ehr.getEntity();
if (level.getWorldBorder().isWithinBounds(entity.blockPosition()) && player.isWithinEntityInteractionRange(entity, 0.0) && TermOpenGuard.handleEntityClick(entity)) ci.cancel();
}
@Inject(method = "pick(F)V", at = @At("RETURN")) private void ec$pickReturn(float partialTicks, CallbackInfo ci) { EarlyClick.afterPick(partialTicks); SimonSaysPractice.afterPick(partialTicks); }
@Inject(method = "handleKeybinds", at = @At("HEAD")) private void ec$noMiss(CallbackInfo ci) { if (Dungeonbreaker.zeroPing()) missTime = 0; }
@Inject(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;startUseItem()V", ordinal = 0)) private void ec$rightClick(CallbackInfo ci) { Performance.addRightClick(); }
@WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/player/Inventory;setSelectedSlot(I)V"))
private void ec$leapHotbar(Inventory inventory, int slot, Operation<Void> original) { if (!LeapMenu.locked()) original.call(inventory, slot); }
@Inject(method = "runTick(Z)V", at = @At("HEAD"), require = 0, expect = 0) private void ec$perfFrame(boolean advance, CallbackInfo ci) { PerfMonitor.frame(); }
@Inject(method = "runTick(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V"), require = 0, expect = 0)
private void ec$perfPacketsBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.PACKETS); }
@Inject(method = "runTick(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/PacketProcessor;processQueuedPackets()V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfPacketsEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.PACKETS); }
@Inject(method = "runTick(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V"), require = 0, expect = 0) private void ec$perfTasksBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.TASKS); }
@Inject(method = "runTick(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;runAllTasks()V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfTasksEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.TASKS); }
@Inject(method = "runTick(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;tick()V"), require = 0, expect = 0) private void ec$perfTickBegin(boolean advance, CallbackInfo ci) { PerfMonitor.tickBegin(); }
@Inject(method = "runTick(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;tick()V", shift = At.Shift.AFTER), require = 0, expect = 0) private void ec$perfTickEnd(boolean advance, CallbackInfo ci) { PerfMonitor.tickEnd(); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V"), require = 0, expect = 0)
private void ec$perfAcquireBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.ACQUIRE); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;acquireNextTexture()V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfAcquireEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.ACQUIRE); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V"), require = 0, expect = 0)
private void ec$perfExtractBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.EXTRACT); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfExtractEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.EXTRACT); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render()V"), require = 0, expect = 0)
private void ec$perfRenderBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.RENDER); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;render()V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfRenderEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.RENDER); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;submit()V"), require = 0, expect = 0)
private void ec$perfSubmitBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.SUBMIT); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/commands/CommandEncoder;submit()V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfSubmitEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.SUBMIT); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V"), require = 0, expect = 0)
private void ec$perfPresentBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.PRESENT); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfPresentEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.PRESENT); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V"), require = 0, expect = 0)
private void ec$perfLimitBegin(boolean advance, CallbackInfo ci) { PerfMonitor.begin(PerfMonitor.LIMITER); }
@Inject(method = "renderFrame(Z)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/FramerateLimiter;limitDisplayFPS(I)V", shift = At.Shift.AFTER), require = 0, expect = 0)
private void ec$perfLimitEnd(boolean advance, CallbackInfo ci) { PerfMonitor.end(PerfMonitor.LIMITER); }
}
