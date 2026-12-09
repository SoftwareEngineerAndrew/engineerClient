package com.engineerclient.mixin;

import com.engineerclient.adr.HudVersions;
import net.minecraft.client.multiplayer.ClientPacketListener;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Change counters for ADR's sidebar/tab capture (HudCapture reads them instead of re-reading both every tick).
// RETURN only runs on the client thread: the netty pass throws out of ensureRunningOnSameThread first.
// Coverage: the client scoreboard (sidebar objective, scores, teams) changes only in these handlers; the tab list's
// PlayerInfo set/fields only in the player info handlers, and its team prefix/suffix via the team handler.
@Mixin(ClientPacketListener.class)
public class TickWaveHudVersionMixin {
    @Inject(method = {"handleSetScore", "handleResetScore", "handleAddObjective", "handleSetDisplayObjective"}, at = @At("RETURN"))
    private void ec$tickWaveSidebar(CallbackInfo ci) {
        HudVersions.sidebar++;
    }

    @Inject(method = "handleSetPlayerTeamPacket", at = @At("RETURN"))
    private void ec$tickWaveTeam(CallbackInfo ci) {
        HudVersions.sidebar++;
        HudVersions.tab++;
    }

    @Inject(method = {"handlePlayerInfoUpdate", "handlePlayerInfoRemove"}, at = @At("RETURN"))
    private void ec$tickWaveTab(CallbackInfo ci) {
        HudVersions.tab++;
    }
}
