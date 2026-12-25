package io.github.aeterna.mixin;

import io.github.aeterna.gui.HudVersions;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// The only writer of the packet-driven HUD version counters (HudVersions.scoreboard / tab). Every reader (sidebar layout cache,
// retained scoreboard unit, tab layer, ADR HudCapture, MapPrediction) reads the same counters.
// Handlers first re-dispatch from the netty thread to the client thread (ensureRunningOnSameThread throws there), so RETURN
// only fires on the client thread after the state is applied. 26.3 handler names verified with javap (HudWaveCTest).
@Mixin(ClientPacketListener.class)
abstract class HudPacketVersionMixin {
   // sidebar objective, scores and team prefixes/suffixes change only in these handlers; scores and objectives also feed
   // the tab list (LIST display slot, HEARTS blink window)
   @Inject(method = {"handleSetScore", "handleResetScore", "handleAddObjective", "handleSetDisplayObjective"}, at = @At("RETURN"))
   private void aeterna$scoreChanged(CallbackInfo ci) {
      HudVersions.scoreboardChanged();
      HudVersions.tabScoreChanged(guiTick());
   }

   @Inject(method = "handleSetPlayerTeamPacket", at = @At("RETURN"))
   private void aeterna$teamChanged(CallbackInfo ci) {
      HudVersions.scoreboardChanged();
      HudVersions.bumpTab();
   }

   @Inject(method = {"handlePlayerInfoUpdate", "handlePlayerInfoRemove", "handleTabListCustomisation"}, at = @At("RETURN"))
   private void aeterna$tabChanged(CallbackInfo ci) {
      HudVersions.bumpTab();
   }

   @Unique
   private static int guiTick() {
      Minecraft mc = Minecraft.getInstance();
      return mc.gui != null ? mc.gui.hud.getGuiTicks() : 0;
   }
}
