package io.github.aeterna.mixin;

import io.github.aeterna.prof.AeternaProfiler;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundLoginPacket;
import net.minecraft.network.protocol.game.ClientboundRespawnPacket;
import net.minecraft.network.protocol.game.ClientboundSetChunkCacheRadiusPacket;
import net.minecraft.network.protocol.game.ClientboundSetSimulationDistancePacket;
import org.spongepowered.asm.mixin.Mixin;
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
      AeternaProfiler.event("packet.login", "", false);
   }

   @Inject(method = "handleRespawn", at = @At("HEAD"), require = 0)
   private void aeterna$respawnEvent(ClientboundRespawnPacket packet, CallbackInfo ci) {
      AeternaProfiler.event("packet.respawn", "", false);
   }

   @Inject(method = "handleSetChunkCacheRadius", at = @At("HEAD"), require = 0)
   private void aeterna$radiusEvent(ClientboundSetChunkCacheRadiusPacket packet, CallbackInfo ci) {
      AeternaProfiler.event("packet.setChunkCacheRadius", "radius=" + packet.getRadius(), false);
   }

   @Inject(method = "handleSetSimulationDistance", at = @At("HEAD"), require = 0)
   private void aeterna$simDistanceEvent(ClientboundSetSimulationDistancePacket packet, CallbackInfo ci) {
      AeternaProfiler.event("packet.setSimulationDistance", "distance=" + packet.simulationDistance(), false);
   }
}
