package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.buffers.GpuBuffer;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.textures.GpuSampler;
import io.github.aeterna.terrain.TerrainDrawStats;
import io.github.aeterna.terrain.TerrainMdiRenderer;
import net.caffeinemc.mods.sodium.client.gpu.device.batch.MultiDrawBatch;
import net.caffeinemc.mods.sodium.client.gpu.device.context.DrawContext;
import net.caffeinemc.mods.sodium.client.render.chunk.DefaultChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.SharedQuadIndexBuffer;
import net.caffeinemc.mods.sodium.client.render.chunk.ShaderChunkRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.lists.ChunkRenderListIterable;
import net.caffeinemc.mods.sodium.client.render.chunk.region.RenderRegion;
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
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Terrain as one multi-draw-indirect per pass (project K, TerrainMdiRenderer). Zero-alloc, non-destructive:
 *  - render(): Sodium's {@code shouldDraw} read (its "anything to draw?" test, before any pass state is touched) is where the MDI path
 *    runs; when it drew the pass, Sodium's body sees an all-false array and skips its per-region loop. Fallback = the original array,
 *    Sodium's code untouched.
 *  - render(): MultiDrawBatch.draw / DrawContext.endDraw only count and time Sodium's own path (A/B numbers).
 *  - rotate(): once per frame (outside any render pass) the MDI ring moves to its next fenced buffer (+ GPU timer harvest).
 *  - prepare(): HEAD (once per frame, CallbackInfo irrelevant) + before each batch's copy into Sodium's indirect ring (direct
 *    encoding: firstInstance stamp, prepare epoch, region table entry).
 *  - delete(): once per renderer teardown, drops region references.
 * Extends ShaderChunkRenderer for begin()/end()/activeProgram (the exact pipeline Sodium would bind, OIT stage included).
 */
@Pseudo
@Mixin(value = DefaultChunkRenderer.class, remap = false)
abstract class SodiumTerrainMdiMixin extends ShaderChunkRenderer {
   @Shadow(remap = false)
   @Final
   private SharedQuadIndexBuffer sharedIndexBuffer;

   @Shadow(remap = false)
   @Final
   private DrawContext drawContext;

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
      if (!TerrainDrawStats.hooksOn) {
         return shouldDraw;
      }
      int passIndex = DefaultTerrainRenderPasses.getPassIndex(renderPass);
      if (!shouldDraw[passIndex]) {
         return shouldDraw;
      }
      GpuBuffer sharedIndex = this.sharedIndexBuffer.getBufferObject();
      if (!TerrainMdiRenderer.gateOrFallback(passIndex, renderPass.isTranslucent() && indexedRenderingEnabled, sharedIndex, pass)) {
         return shouldDraw;
      }
      this.begin(renderPass, stage);
      boolean drawn = TerrainMdiRenderer.tryRender(
         passIndex, this.activeProgram, renderLists, renderPass, camera, indexedRenderingEnabled, pass, terrainSampler, uniformData,
         sectionTimeInfo, sharedIndex, this.drawContext
      );
      if (drawn) {
         this.end();
         return TerrainMdiRenderer.HANDLED;
      }
      return shouldDraw;
   }

   // Counts Sodium's own draws (A/B numbers) and, after a mid-pass MDI failure (audit B2), suppresses the draws of regions MDI already drew.
   @WrapWithCondition(
      method = "render",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;draw(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V"
      ),
      remap = false
   )
   private boolean aeterna$countOldDraw(MultiDrawBatch batch, DrawContext context) {
      return !TerrainDrawStats.hooksOn || TerrainMdiRenderer.noteOldDraw(batch);
   }

   @WrapWithCondition(
      method = "render",
      at = @At(value = "INVOKE", target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;endDraw()V"),
      remap = false
   )
   private boolean aeterna$timeOldPass(
      DrawContext context, @Local(argsOnly = true) TerrainRenderPass renderPass, @Local(argsOnly = true) boolean indexedRenderingEnabled,
      @Local(argsOnly = true) RenderPass pass
   ) {
      if (TerrainDrawStats.hooksOn) {
         TerrainMdiRenderer.noteOldEnd(renderPass.isTranslucent() && indexedRenderingEnabled, pass);
      }
      return true;
   }

   // --- audit P1 direct encoding: prepare() (no render pass open) is where Sodium copies each batch into its indirect ring.
   // Once per frame: a new prepare epoch (a batch not copied by this epoch is never drawn from the ring).
   @Inject(method = "prepare", at = @At("HEAD"), remap = false)
   private void aeterna$terrainMdiPrepareBegin(ChunkRenderListIterable renderLists, CameraTransform camera, boolean indexed, CallbackInfo ci) {
      TerrainMdiRenderer.onPrepareBegin();
   }

   // Right before Sodium's copy: stamp firstInstance (region id / Sodium's 0), mark the batch prepared, sync the region table entry.
   @WrapWithCondition(
      method = "prepare",
      at = @At(
         value = "INVOKE",
         target = "Lnet/caffeinemc/mods/sodium/client/gpu/device/batch/MultiDrawBatch;prepare(Lnet/caffeinemc/mods/sodium/client/gpu/device/context/DrawContext;)V"
      ),
      remap = false
   )
   private boolean aeterna$terrainMdiPrepareBatch(MultiDrawBatch batch, DrawContext context, @Local RenderRegion region) {
      TerrainMdiRenderer.onPrepareBatch(region, batch);
      return true;
   }

   // --- audit B6: renderer teardown (world swap / reload / disconnect) drops every reference to this renderer's regions
   @Inject(method = "delete", at = @At("HEAD"), remap = false)
   private void aeterna$terrainMdiDelete(CallbackInfo ci) {
      TerrainMdiRenderer.onRendererDeleted();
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
