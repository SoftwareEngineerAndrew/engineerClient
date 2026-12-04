package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.VertexReplay;
import io.github.aeterna.residency.SkullBlockResident;
import io.github.aeterna.residency.SkullRenderStateHolder;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.blockentity.SkullBlockRenderer;
import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SkullBlockRenderer.class)
abstract class SkullBlockRendererMixin {
   @Unique
   private boolean aeterna$pushedHint;

   @Inject(
      method = "submit(Lnet/minecraft/client/renderer/blockentity/state/SkullBlockRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
      at = @At("HEAD")
   )
   private void aeterna$pushSkullHint(
      SkullBlockRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera, CallbackInfo ci
   ) {
      this.aeterna$pushedHint = false;
      if (Aeterna.enabled && Aeterna.gpuRetained && state instanceof SkullRenderStateHolder holder) {
         SkullBlockResident resident = holder.aeterna$skullResident();
         if (resident != null && ModCompat.shouldRetainSkullBlock(resident.skull)) {
            VertexReplay.pending = resident.hint;
            VertexReplay.pendingSkull = resident;
            this.aeterna$pushedHint = true;
         }
      }
   }

   @Inject(
      method = "submit(Lnet/minecraft/client/renderer/blockentity/state/SkullBlockRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V",
      at = @At("RETURN")
   )
   private void aeterna$popSkullHint(
      SkullBlockRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera, CallbackInfo ci
   ) {
      if (this.aeterna$pushedHint) {
         VertexReplay.pending = null;
         VertexReplay.pendingSkull = null;
         this.aeterna$pushedHint = false;
      }
   }
}
