package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.aeterna.gui.HudVersions;
import net.minecraft.network.PacketProcessor;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Counts packets the client thread handles (each Queue.poll in processQueuedPackets hands one to handle()). Zero-alloc:
// EngineerHudCache.oncePerTick re-reads mod state when this moved, so a widget whose state a packet changed between ticks
// redraws in the same frame a live draw would have shown it. 26.3 bytecode pinned by HudWaveCTest.
@Mixin(PacketProcessor.class)
abstract class HudPacketEpochMixin {
   @ModifyExpressionValue(method = "processQueuedPackets", at = @At(value = "INVOKE", target = "Ljava/util/Queue;poll()Ljava/lang/Object;"))
   private Object aeterna$countPacket(Object packet) {
      if (packet != null) {
         HudVersions.packetHandled();
      }
      return packet;
   }
}
