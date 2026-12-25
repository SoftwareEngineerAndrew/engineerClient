package io.github.aeterna.mixin;

import io.github.aeterna.HookGuard;
import io.github.aeterna.MotionProbe;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundEntityPositionSyncPacket;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
abstract class ClientPacketListenerProbeMixin {
   @Inject(method = "handleMoveEntity", at = @At("HEAD"))
   private void aeterna$probeMove(ClientboundMoveEntityPacket packet, CallbackInfo ci) {
      if (MotionProbe.active && Minecraft.getInstance().isSameThread()) {
         try {
            MotionProbe.packet(packet.hasPosition() ? "M" : "R", ((MoveEntityPacketAccessor)packet).aeterna$entityId());
         } catch (Throwable t) {
            HookGuard.failed(HookGuard.MOTION_PROBE, t);
         }
      }
   }

   @Inject(method = "handleEntityPositionSync", at = @At("HEAD"))
   private void aeterna$probeSync(ClientboundEntityPositionSyncPacket packet, CallbackInfo ci) {
      if (MotionProbe.active && Minecraft.getInstance().isSameThread()) {
         aeterna$probe("S", packet.id());
      }
   }

   @Inject(method = "handleTeleportEntity", at = @At("HEAD"))
   private void aeterna$probeTeleport(ClientboundTeleportEntityPacket packet, CallbackInfo ci) {
      if (MotionProbe.active && Minecraft.getInstance().isSameThread()) {
         aeterna$probe("T", packet.id());
      }
   }

   @Unique
   private static void aeterna$probe(String kind, int id) {
      try {
         MotionProbe.packet(kind, id);
      } catch (Throwable t) {
         HookGuard.failed(HookGuard.MOTION_PROBE, t);
      }
   }
}
