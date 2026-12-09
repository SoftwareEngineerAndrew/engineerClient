package io.github.aeterna.mixin;

import io.github.aeterna.gui.HudVersions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoRemovePacket;
import net.minecraft.network.protocol.game.ClientboundPlayerInfoUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundResetScorePacket;
import net.minecraft.network.protocol.game.ClientboundSetDisplayObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetObjectivePacket;
import net.minecraft.network.protocol.game.ClientboundSetPlayerTeamPacket;
import net.minecraft.network.protocol.game.ClientboundSetScorePacket;
import net.minecraft.network.protocol.game.ClientboundTabListPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Tab list layer version: bumped at RETURN of every handler that changes what PlayerTabOverlay draws. Handlers first
// re-dispatch from the netty thread to the client thread (ensureRunningOnSameThread throws there), so RETURN only fires
// on the client thread after the state is applied. 26.3 handler names/descriptors verified with javap.
@Mixin(ClientPacketListener.class)
abstract class TabListVersionMixin {
   @Inject(method = "handlePlayerInfoUpdate", at = @At("RETURN"))
   private void aeterna$tabInfoUpdate(ClientboundPlayerInfoUpdatePacket packet, CallbackInfo ci) {
      HudVersions.bumpTab();
   }

   @Inject(method = "handlePlayerInfoRemove", at = @At("RETURN"))
   private void aeterna$tabInfoRemove(ClientboundPlayerInfoRemovePacket packet, CallbackInfo ci) {
      HudVersions.bumpTab();
   }

   @Inject(method = "handleTabListCustomisation", at = @At("RETURN"))
   private void aeterna$tabHeaderFooter(ClientboundTabListPacket packet, CallbackInfo ci) {
      HudVersions.bumpTab();
   }

   @Inject(method = "handleSetPlayerTeamPacket", at = @At("RETURN"))
   private void aeterna$tabTeam(ClientboundSetPlayerTeamPacket packet, CallbackInfo ci) {
      HudVersions.bumpTab();
   }

   @Inject(method = "handleAddObjective", at = @At("RETURN"))
   private void aeterna$tabObjective(ClientboundSetObjectivePacket packet, CallbackInfo ci) {
      HudVersions.tabScoreChanged(guiTick());
   }

   @Inject(method = "handleSetDisplayObjective", at = @At("RETURN"))
   private void aeterna$tabDisplayObjective(ClientboundSetDisplayObjectivePacket packet, CallbackInfo ci) {
      HudVersions.tabScoreChanged(guiTick());
   }

   @Inject(method = "handleSetScore", at = @At("RETURN"))
   private void aeterna$tabScore(ClientboundSetScorePacket packet, CallbackInfo ci) {
      HudVersions.tabScoreChanged(guiTick());
   }

   @Inject(method = "handleResetScore", at = @At("RETURN"))
   private void aeterna$tabResetScore(ClientboundResetScorePacket packet, CallbackInfo ci) {
      HudVersions.tabScoreChanged(guiTick());
   }

   @org.spongepowered.asm.mixin.Unique
   private static int guiTick() {
      Minecraft mc = Minecraft.getInstance();
      return mc.gui != null ? mc.gui.hud.getGuiTicks() : 0;
   }
}
