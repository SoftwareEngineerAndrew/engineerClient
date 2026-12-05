package com.devgineerclient.mixin;

import com.devgineerclient.recorder.WorldCapture;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Recorder `mapfull`. handleMapItemData hops to game thread first (ensureRunningOnSameThread throws on net thread), so TAIL = game thread w/ patch applied.
// require=0: if target moves only this line lost; packet line still has the patch.
@Mixin(ClientPacketListener.class)
public class MapAppliedMixin {

    @Inject(
        method = "handleMapItemData(Lnet/minecraft/network/protocol/game/ClientboundMapItemDataPacket;)V",
        at = @At("TAIL"),
        require = 0,
        expect = 0
    )
    private void dc$mapApplied(ClientboundMapItemDataPacket packet, CallbackInfo ci) {
        try {
            WorldCapture.mapApplied(packet);
        } catch (Throwable ignored) {
            // never let recorder break the game
        }
    }
}
