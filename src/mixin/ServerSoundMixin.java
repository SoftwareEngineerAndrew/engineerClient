package com.engineerclient.mixin;

import com.engineerclient.visual.Sounds;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// handlers first run on network thread only to re-dispatch to game thread
@Mixin(ClientPacketListener.class)
public abstract class ServerSoundMixin {
    @Inject(method = {"handleSoundEvent", "handleSoundEntityEvent"}, at = @At("HEAD"))
    private void ec$serverSoundStart(CallbackInfo ci) {
        if (Minecraft.getInstance().isSameThread()) Sounds.fromServer = true;
    }

    @Inject(method = {"handleSoundEvent", "handleSoundEntityEvent"}, at = @At("RETURN"))
    private void ec$serverSoundEnd(CallbackInfo ci) {
        if (Minecraft.getInstance().isSameThread()) Sounds.fromServer = false;
    }

    // Creeper Beams lantern sounds & M7 Relics death-throes sounds, read on the client thread in packet order where
    // ServerUtils.clientServerTick matches the sound's exact server tick (a mc.execute hop runs after the packet queue).
    @Inject(method = "handleSoundEvent", at = @At("HEAD"))
    private void ec$beamsSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (!Minecraft.getInstance().isSameThread()) return;
        com.adm.features.impl.dungeon.puzzlesolvers.BeamsSolver.onSound(packet);
        com.engineerclient.dungeon.Relics.onSound(packet);
    }
}
