package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.RenderStateCache;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.level.chunk.DataLayer;
import net.minecraft.world.level.lighting.LevelLightEngine;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Project J pose-only refresh: every mutation entry point of the CLIENT level's light engine bumps the light epoch, so a live
// entity's cached packed light is recomputed the same frame its block / sky light can have changed (light packets, block updates,
// chunk light enable / retain, propagation). The integrated server's engine is ignored. Non-cancellable HEAD injects only.
@Mixin(LevelLightEngine.class)
abstract class LightEpochMixin {
   @Unique
   private void aeterna$bump() {
      ClientLevel level = Minecraft.getInstance().level;
      if (level != null && (Object)this == level.getLightEngine()) {
         RenderStateCache.bumpLightEpoch();
      }
   }

   @Inject(method = "checkBlock", at = @At("HEAD"))
   private void aeterna$checkBlock(BlockPos pos, CallbackInfo ci) {
      this.aeterna$bump();
   }

   @Inject(method = "updateSectionStatus", at = @At("HEAD"))
   private void aeterna$sectionStatus(SectionPos pos, boolean sectionEmpty, CallbackInfo ci) {
      this.aeterna$bump();
   }

   @Inject(method = "setLightEnabled", at = @At("HEAD"))
   private void aeterna$lightEnabled(ChunkPos pos, boolean enable, CallbackInfo ci) {
      this.aeterna$bump();
   }

   @Inject(method = "propagateLightSources", at = @At("HEAD"))
   private void aeterna$propagate(ChunkPos pos, CallbackInfo ci) {
      this.aeterna$bump();
   }

   @Inject(method = "queueSectionData", at = @At("HEAD"))
   private void aeterna$sectionData(LightLayer layer, SectionPos pos, @Nullable DataLayer data, CallbackInfo ci) {
      this.aeterna$bump();
   }

   @Inject(method = "retainData", at = @At("HEAD"))
   private void aeterna$retain(ChunkPos pos, boolean retain, CallbackInfo ci) {
      this.aeterna$bump();
   }

   // the queued changes become readable here
   @ModifyReturnValue(method = "runLightUpdates", at = @At("RETURN"))
   private int aeterna$ran(int count) {
      if (count != 0) {
         this.aeterna$bump();
      }
      return count;
   }
}
