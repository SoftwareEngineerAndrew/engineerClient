package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import net.minecraft.network.protocol.Packet;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: time of every main-thread packet handler, by packet type (which handler made a 16-27 ms frame).
@Mixin(targets = "net.minecraft.network.PacketProcessor$ListenerAndPacket")
abstract class ProfPacketTimingMixin {
   @Shadow
   public abstract Packet<?> packet();

   @Unique
   private long aeterna$startNs;

   @Inject(method = "handle", at = @At("HEAD"), require = 0)
   private void aeterna$packetBegin(CallbackInfo ci) {
      this.aeterna$startNs = AeternaProfiler.active ? System.nanoTime() : 0L;
   }

   @Inject(method = "handle", at = @At("RETURN"), require = 0)
   private void aeterna$packetEnd(CallbackInfo ci) {
      if (this.aeterna$startNs != 0L) {
         AeternaProfiler.recordPacket(this.packet().getClass(), System.nanoTime() - this.aeterna$startNs);
         this.aeterna$startNs = 0L;
      }
   }
}
