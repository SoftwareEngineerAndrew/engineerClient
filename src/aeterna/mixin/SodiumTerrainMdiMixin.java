package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import io.github.aeterna.terrain.TerrainMdiRenderer;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.context.DrawContext;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.DefaultTerrainRenderPasses;
import net.caffeinemc.mods.sodium.client.render.chunk.terrain.TerrainRenderPass;
import net.caffeinemc.mods.sodium.client.render.chunk.vertex.format.ChunkVertexType;
import net.caffeinemc.mods.sodium.client.render.viewport.CameraTransform;
import net.minecraft.client.renderer.oit.OitStage;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.Opcodes;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Terrain as one multi-draw-indirect per pass (project K, TerrainMdiRenderer). Zero-alloc, non-destructive:
 *  - render(): Sodium's {@code shouldDraw} read (its "anything to draw?" test, before any pass state is touched) is where the MDI path
 *    runs; when it drew the pass, Sodium's body sees an all-false array and skips its per-region loop. Fallback = the original array,
 *    Sodium's code untouched.
 *  - render(): MultiDrawBatch.draw / DrawContext.endDraw only count and time Sodium's own path (A/B numbers).
 *  - rotate(): once per frame (outside any render pass) the MDI ring moves to its next fenced buffer.
 * Extends ShaderChunkRenderer for begin()/end()/activeProgram (the exact pipeline Sodium would bind, OIT stage included).
 */
@Pseudo
@Mixin(value = DefaultChunkRenderer.class, remap = false)
abstract class SodiumTerrainMdiMixin extends ShaderChunkRenderer {
   @Shadow(remap = false)
   @Final
   private SharedQuadIndexBuffer sharedIndexBuffer;

   SodiumTerrainMdiMixin(ChunkVertexType vertexType) {
      super(vertexType);
   }

   @ModifyExpressionValue(
      method = "render",
      at = @At(
         value = "FIELD",
         target = "Lnet/caffeinemc/mods/sodium/client/render/chunk/DefaultChunkRenderer;shouldDraw:[Z",
         opcode = Opcodes.GETFIELD
      ),
      remap = false
   )
   private boolean[] aeterna$terrainMdi(
      boolean[] shouldDraw,
      @Local(argsOnly = true) ChunkRenderListIterable renderLists,
      @Local(argsOnly = true) TerrainRenderPass renderPass,
      @Local(argsOnly = true) CameraTransform camera,
      @Local(argsOnly = true) boolean indexedRenderingEnabled,
      @Local(argsOnly = true) RenderPass pass,
      @Local(argsOnly = true) GpuSampler terrainSampler,
      @Local(argsOnly = true) GpuBufferSlice uniformData,
      @Local(argsOnly = true) GpuBuffer sectionTimeInfo,
      @Local(argsOnly = true) @Nullable OitStage stage
   ) {
      int passIndex = DefaultTerrainRenderPasses.getPassIndex(renderPass);
      if (!shouldDraw[passIndex]) {
         return shouldDraw;
      }
      GpuBuffer sharedIndex = this.sharedIndexBuffer.getBufferObject();
      if (!TerrainMdiRenderer.gateOrFallback(passIndex, renderPass.isTranslucent() && indexedRenderingEnabled, sharedIndex)) {
         return shouldDraw;
      }
      this.begin(renderPass, stage);
      boolean drawn = TerrainMdiRenderer.tryRender(
         passIndex, this.activeProgram, renderLists, renderPass, camera, indexedRenderingEnabled, pass, terrainSampler, uniformData,
         sectionTimeInfo, sharedIndex
      );
      if (drawn) {
         this.end();
         return TerrainMdiRenderer.HANDLED;
      }
      return shouldDraw;
   }

   @WrapWithCondition(
      method = "render",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V"
      ),
      remap = false
   )
   private boolean aeterna$countOldDraw(MultiDrawBatch batch, DrawContext context) {
      TerrainMdiRenderer.noteOldDraw(batch);
      return true;
   }

   @WrapWithCondition(
      method = "render",
      at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;endDraw()V"),
      remap = false
   )
   private boolean aeterna$timeOldPass(
      DrawContext context, @Local(argsOnly = true) TerrainRenderPass renderPass, @Local(argsOnly = true) boolean indexedRenderingEnabled
   ) {
      TerrainMdiRenderer.noteOldEnd(renderPass.isTranslucent() && indexedRenderingEnabled);
      return true;
   }

   @WrapWithCondition(
      method = "rotate",
      at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;rotate()V"),
      remap = false
   )
   private boolean aeterna$rotateMdiRing(DrawContext context) {
      TerrainMdiRenderer.onSodiumRotate();
      return true;
   }
}
