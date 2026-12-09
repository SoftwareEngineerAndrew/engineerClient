package io.github.aeterna.mixin;

import io.github.aeterna.HookGuard;
import io.github.aeterna.prof.AeternaProfiler;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.ClientboundSetSimulationDistancePacket;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// /aeterna prof: server packets that swap worlds or change render distance (candidate triggers for renderer reloads).
// Handlers first run on the netty thread (and bounce to the main thread); AeternaProfiler.event only records on the
// render thread, so each packet is logged once.
@Mixin(ClientPacketListener.class)
abstract class ProfPacketEventsMixin {
   @Inject(method = "handleLogin", at = @At("HEAD"), require = 0)
   private void aeterna$loginEvent(ClientboundLoginPacket packet, CallbackInfo ci) {
      aeterna$event("packet.login", "");
   }

   @Inject(method = "handleRespawn", at = @At("HEAD"), require = 0)
   private void aeterna$respawnEvent(ClientboundRespawnPacket packet, CallbackInfo ci) {
      aeterna$event("packet.respawn", "");
   }

   @Inject(method = "handleSetChunkCacheRadius", at = @At("HEAD"), require = 0)
   private void aeterna$radiusEvent(ClientboundSetChunkCacheRadiusPacket packet, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         aeterna$event("packet.setChunkCacheRadius", "radius=" + packet.getRadius());
      }
   }

   @Inject(method = "handleSetSimulationDistance", at = @At("HEAD"), require = 0)
   private void aeterna$simDistanceEvent(ClientboundSetSimulationDistancePacket packet, CallbackInfo ci) {
      if (AeternaProfiler.active) {
         aeterna$event("packet.setSimulationDistance", "distance=" + packet.simulationDistance());
      }
   }

   @Unique
   private static void aeterna$event(String name, String detail) {
      try {
         AeternaProfiler.event(name, detail, false);
      } catch (Throwable t) {
         HookGuard.failed(HookGuard.PROF_PACKET_EVENT, t);
      }
   }
}
