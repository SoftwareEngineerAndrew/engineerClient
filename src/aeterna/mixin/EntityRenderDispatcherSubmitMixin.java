package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.LiveStateStats;
import io.github.aeterna.StateKey;
import io.github.aeterna.SubmitReplay;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Runs for every entity submit every frame: a @Redirect, because a wrapped call boxes its five arguments into an Object[] per
// call (6 MB/s on a 500-entity island). No installed mod targets this call; MixinExtras wrappers from others still compose over it.
@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherSubmitMixin {
   @SuppressWarnings({"unchecked", "rawtypes"})
   @Redirect(
      method = "submit",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V"
      )
   )
   private void aeterna$replaySubmit(
      EntityRenderer renderer,
      EntityRenderState state,
      PoseStack poseStack,
      SubmitNodeCollector collector,
      CameraRenderState camera
   ) {
      boolean timed = LiveStateStats.timed;
      long t0 = timed ? System.nanoTime() : 0L;
      if (SubmitReplay.tryReplay(renderer, state, poseStack, collector, camera)) {
         if (timed) {
            StateKey.noteSubmit(state, StateKey.SUB_REPLAY, System.nanoTime() - t0);
         }
         return;
      }

      SubmitNodeCollector target = SubmitReplay.beginRecord(state, poseStack, collector);
      try {
         renderer.submit(state, poseStack, target, camera);
      } finally {
         SubmitReplay.endRecord(state, poseStack);
         if (timed) {
            StateKey.noteSubmit(state, target != collector ? StateKey.SUB_RECORD : StateKey.SUB_PLAIN, System.nanoTime() - t0);
         }
      }
   }
}
