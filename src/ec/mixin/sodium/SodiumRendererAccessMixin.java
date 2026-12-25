package com.engineerclient.mixin.sodium;

import com.engineerclient.performance.ChunkBuildState;
import com.engineerclient.performance.LatchAccess;
import com.engineerclient.performance.SodiumRendererAccess;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.ChunkRenderMatrices;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.client.render.chunk.UniformBufferManager;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

// Late-latch access to Sodium's renderer, and its render-time fallback: a latch still armed when terrain is about to be prepared
// for drawing (the extract-time one did not run) runs there.
@Pseudo
@Mixin(value = SodiumWorldRenderer.class, remap = false)
public abstract class SodiumRendererAccessMixin implements SodiumRendererAccess {
   @Shadow(remap = false) private RenderSectionManager renderSectionManager;
   @Shadow(remap = false) private UniformBufferManager uniformBufferManager;

   @Override
   public @Nullable RenderSectionManager ec$renderSectionManager() {
      return this.renderSectionManager;
   }

   @Override
   public @Nullable UniformBufferManager ec$uniformBufferManager() {
      return this.uniformBufferManager;
   }

   @WrapWithCondition(
      method = "prepareChunkRendering",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/RenderSectionManager;prepareChunkRendering(Lnet/caffeinemc/mods/sodium/client/render/chunk/ChunkRenderMatrices;DDDZ)V"
      ),
      remap = false
   )
   private boolean ec$latchBeforeTerrain(RenderSectionManager rsm, ChunkRenderMatrices matrices, double x, double y, double z, boolean b) {
      if (ChunkBuildState.anyArmed && (Object)rsm instanceof LatchAccess latch && latch.ec$latchArmed()) {
         latch.ec$latch(this.uniformBufferManager, ChunkBuildState.SITE_RENDER);
      }
      return true;
   }
}
