package com.engineerclient.mixin;

import com.engineerclient.misc.EtherSound;
import com.adm.events.PacketEvent;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// 0 Ping Etherwarp Sound: ADM Etherwarp swaps server sound for its own on packet arrival; if camera already played the warp, drop packet before ADM replays it.
@Mixin(targets = "com.adm.features.impl.render.Etherwarp$1", remap = false)
public abstract class EtherSoundCoreMixin {
    @Inject(method = "invoke(Lnet/minecraft/network/protocol/game/ClientboundSoundPacket;Lcom/adm/events/PacketEvent$Receive;)V",
            at = @At("HEAD"), cancellable = true, require = 0)
    private void ec$etherSound(ClientboundSoundPacket packet, PacketEvent.Receive event, CallbackInfo ci) {
        try {
            if (EtherSound.swallow(packet)) {
                event.cancel();
                ci.cancel();
            }
        } catch (Throwable ignored) {
        }
    }
}
