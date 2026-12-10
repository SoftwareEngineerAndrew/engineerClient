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

    // Creeper Beams lantern sounds, read where the client handles them: in packet order, so the arrow that made the sound is still
    // in the world and ServerUtils.clientServerTick is the sound's own tick (a mc.execute hop runs after the whole packet queue).
    @Inject(method = "handleSoundEvent", at = @At("HEAD"))
    private void ec$beamsSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (Minecraft.getInstance().isSameThread()) com.adm.features.impl.dungeon.puzzlesolvers.BeamsSolver.onSound(packet);
    }
}
