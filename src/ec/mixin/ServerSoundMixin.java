package com.engineerclient.mixin;

import com.engineerclient.visual.Sounds;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundSoundEntityPacket;
import net.minecraft.network.protocol.game.ClientboundSoundPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// handlers first run on network thread only to re-dispatch to game thread; WrapMethod with try/finally ensures
// Sounds.fromServer never leaks true when another mixin cancels or throws inside handleSoundEvent.
@Mixin(ClientPacketListener.class)
public abstract class ServerSoundMixin {
    @WrapMethod(method = "handleSoundEvent")
    private void ec$wrapSoundEvent(ClientboundSoundPacket packet, Operation<Void> original) {
        if (!Minecraft.getInstance().isSameThread()) {
            original.call(packet);
            return;
        }
        boolean prev = Sounds.fromServer;
        Sounds.fromServer = true;
        try {
            original.call(packet);
        } finally {
            Sounds.fromServer = prev;
        }
    }

    @WrapMethod(method = "handleSoundEntityEvent")
    private void ec$wrapSoundEntityEvent(ClientboundSoundEntityPacket packet, Operation<Void> original) {
        if (!Minecraft.getInstance().isSameThread()) {
            original.call(packet);
            return;
        }
        boolean prev = Sounds.fromServer;
        Sounds.fromServer = true;
        try {
            original.call(packet);
        } finally {
            Sounds.fromServer = prev;
        }
    }

    // Creeper Beams lantern sounds & M7 Relics death-throes sounds, read on the client thread in packet order where
    // ServerUtils.clientServerTick matches the sound's exact server tick (a mc.execute hop runs after the packet queue).
    @Inject(method = "handleSoundEvent", at = @At("HEAD"))
    private void ec$beamsSound(ClientboundSoundPacket packet, CallbackInfo ci) {
        if (!Minecraft.getInstance().isSameThread()) return;
        adm.ec.features.impl.dungeon.puzzlesolvers.BeamsSolver.onSound(packet);
        com.engineerclient.dungeon.Relics.onSound(packet);
    }
}
