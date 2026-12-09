package com.engineerclient.mixin;

import adm.line.Encoder;
import com.adm.utils.ServerUtils;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
public class LosslessPacketProcessorMixin {
    @Shadow @Final private Packet<?> packet;

    @Inject(method = "handle", at = @At("HEAD"))
    private void ec$losslessTold(CallbackInfo ci) {
        // ServerUtils' tick marker rides the same queue but never came from the server
        if (Encoder.enabled && !ServerUtils.isTickMarker(packet)) Encoder.INSTANCE.told(packet);
    }
}
