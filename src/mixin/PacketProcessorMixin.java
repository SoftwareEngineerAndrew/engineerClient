package adm.mixin;

import adm.features.performance.AdmPacketEntry;
import adm.features.performance.PerfMonitor;
import adm.line.Encoder;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
public abstract class PacketProcessorMixin implements AdmPacketEntry {
    @Shadow @Final private Packet<?> packet;
    @Shadow public abstract void handle();

    @Override
    public Packet<?> adm$packet() {
        return this.packet;
    }

    @Override
    public void adm$handle() {
        this.handle();
    }

    @Inject(method = "handle", at = @At("HEAD"))
    private void adm$told(CallbackInfo ci) {
        Encoder.INSTANCE.told(packet);
        PerfMonitor.beginPacket();
    }

    @Inject(method = "handle", at = @At("RETURN"))
    private void adm$pktEnd(CallbackInfo ci) {
        PerfMonitor.endPacket(packet);
    }
}
