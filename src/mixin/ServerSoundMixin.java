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

// Each handler first runs on the network thread only to hand itself to the game thread.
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
}
