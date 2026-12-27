package com.engineerclient.mixin;

import com.engineerclient.misc.EtherSound;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 0 Ping Etherwarp Sound: drop server's etherwarp sound when client-side warp already played it.
@Mixin(ClientPacketListener.class)
public abstract class EtherSoundMixin {
    @Inject(method = "handleSoundEvent", at = @At("HEAD"), cancellable = true)
    private void ec$etherSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (!Minecraft.getInstance().isSameThread()) return;
        try {
            if (EtherSound.swallow(packet)) ci.cancel();
        } catch (Throwable ignored) {
        }
    }
}
