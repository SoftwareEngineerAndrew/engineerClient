package com.engineerclient.mixin;
import com.engineerclient.misc.*; import com.engineerclient.render.Visibility; import com.engineerclient.secretping.EarlyPickup; import com.engineerclient.skyblock.PingMenus; import com.engineerclient.tpmaze.TeamTpMaze;
import com.engineerclient.visual.Sounds; import net.minecraft.client.Minecraft; import net.minecraft.client.gui.screens.*; import net.minecraft.client.multiplayer.*; import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.*; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ClientPacketListener.class)
public abstract class ClientPacketListenerMixin {
@Inject(method = "handleTakeItemEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/PacketUtils;ensureRunningOnSameThread(Lnet/minecraft/network/protocol/Packet;Lnet/minecraft/network/PacketListener;Lnet/minecraft/network/PacketProcessor;)V", shift = At.Shift.AFTER), cancellable = true)
private void ec$takenAlready(ClientboundTakeItemEntityPacket packet, CallbackInfo ci) { if (EarlyPickup.takenAlready(packet)) ci.cancel(); }
@Inject(method = "handleSoundEvent", at = @At("HEAD"), cancellable = true) private void ec$etherSound(ClientboundSoundPacket packet, CallbackInfo ci) { try { if (EtherSound.swallow(packet)) ci.cancel(); } catch (Throwable ignored) {} }
@Inject(method = {"handleSoundEvent", "handleSoundEntityEvent"}, at = @At("HEAD")) private void ec$serverSoundStart(CallbackInfo ci) { if (Minecraft.getInstance().isSameThread()) Sounds.fromServer = true; }
@Inject(method = {"handleSoundEvent", "handleSoundEntityEvent"}, at = @At("RETURN")) private void ec$serverSoundEnd(CallbackInfo ci) { if (Minecraft.getInstance().isSameThread()) Sounds.fromServer = false; }
@Inject(method = "sendCommand", at = @At("RETURN")) private void ec$pmCommand(String command, CallbackInfo ci) { PingMenus.onCommand(command); }
@Inject(method = "sendUnattendedCommand", at = @At("RETURN")) private void ec$pmUnattended(String command, Screen screen, CallbackInfo ci) { PingMenus.onCommand(command); }
@Inject(method = "handleOpenScreen", at = @At("HEAD"), cancellable = true) private void ec$pmOpen(ClientboundOpenScreenPacket packet, CallbackInfo ci) { if (Minecraft.getInstance().isSameThread() && PingMenus.onOpen(packet)) ci.cancel(); }
@Inject(method = "handleContainerContent", at = @At("TAIL")) private void ec$pmContent(ClientboundContainerSetContentPacket packet, CallbackInfo ci) { PingMenus.onContent(packet); }
@Inject(method = "handleContainerSetSlot", at = @At("TAIL")) private void ec$pmSlot(ClientboundContainerSetSlotPacket packet, CallbackInfo ci) { PingMenus.onSlotUpdate(packet); }
@Inject(method = "handleContainerClose", at = @At("HEAD"), cancellable = true) private void ec$pmClose(ClientboundContainerClosePacket packet, CallbackInfo ci) { if (Minecraft.getInstance().isSameThread() && PingMenus.onServerClose()) ci.cancel(); }
@Inject(method = {"handleSetScore", "handleResetScore", "handleAddObjective", "handleSetDisplayObjective", "handleSetPlayerTeamPacket"}, at = @At("RETURN")) private void ec$scoreboardChanged(CallbackInfo ci) { ScoreboardLines.markDirty(); }
@Inject(method = "startWaitingForNewLevel", at = @At("TAIL")) private void ec$skipLoadingScreen(LocalPlayer player, ClientLevel level, LevelLoadingScreen.Reason reason, CallbackInfo ci) {
if (Visibility.closesLoadingScreenEarly() && Minecraft.getInstance().gui.screen() instanceof LevelLoadingScreen screen) screen.onClose();
}
@Inject(method = "handleMovePlayer", at = @At("HEAD")) private void ec$movePlayerHead(ClientboundPlayerPositionPacket packet, CallbackInfo ci) { if (!Minecraft.getInstance().isSameThread()) return;
try { TeamTpMaze.ownTeleport(packet); } catch (Throwable ignored) {}
LocalPlayer p = Minecraft.getInstance().player;
if (p != null) try { Zpew.beforeTeleport(p.getX(), p.getY(), p.getZ()); } catch (Throwable ignored) {}
}
@Inject(method = "handleMovePlayer", at = @At("TAIL"))
private void ec$zpewTeleport(ClientboundPlayerPositionPacket packet, CallbackInfo ci) { LocalPlayer p = Minecraft.getInstance().player; if (p != null) try { Zpew.onTeleportApplied(p.getX(), p.getY(), p.getZ()); } catch (Throwable ignored) {} }
}
