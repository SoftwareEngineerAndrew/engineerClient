package io.github.aeterna.mixin;

import io.github.aeterna.MotionProbe;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerProbeMixin {
   @Inject(method = "handleMoveEntity", at = @At("HEAD"))
   private void aeterna$probeMove(ClientboundMoveEntityPacket packet, CallbackInfo ci) {
      if (MotionProbe.active && Minecraft.getInstance().isSameThread()) {
         MotionProbe.packet(packet.hasPosition() ? "M" : "R", ((MoveEntityPacketAccessor)packet).aeterna$entityId());
      }
   }

   @Inject(method = "handleEntityPositionSync", at = @At("HEAD"))
   private void aeterna$probeSync(ClientboundEntityPositionSyncPacket packet, CallbackInfo ci) {
      if (MotionProbe.active && Minecraft.getInstance().isSameThread()) {
         MotionProbe.packet("S", packet.id());
      }
   }

   @Inject(method = "handleTeleportEntity", at = @At("HEAD"))
   private void aeterna$probeTeleport(ClientboundTeleportEntityPacket packet, CallbackInfo ci) {
      if (MotionProbe.active && Minecraft.getInstance().isSameThread()) {
         MotionProbe.packet("T", packet.id());
      }
   }
}
