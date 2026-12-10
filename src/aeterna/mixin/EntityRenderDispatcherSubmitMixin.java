package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.LiveStateStats;
import io.github.aeterna.ReplayRoute;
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
      // ReplayRoute: on its sampled frames a live state's submit is timed by kind, and the submits it makes carry a slot their
      // prepare is timed into
      ReplayRoute route = ReplayRoute.anyMeasuring ? ReplayRoute.measuringFor(state) : null;
      ReplayRoute.Slot slot = route == null ? null : ReplayRoute.acquire(route);
      Object outer = ReplayRoute.owner;
      if (slot != null) {
         ReplayRoute.owner = slot;
      }
      long t0 = timed || slot != null ? System.nanoTime() : 0L;
      int kind = StateKey.SUB_REPLAY;
      try {
         if (SubmitReplay.tryReplay(renderer, state, poseStack, collector, camera)) {
            return;
         }
         SubmitNodeCollector target = SubmitReplay.beginRecord(state, poseStack, collector);
         kind = target != collector ? StateKey.SUB_RECORD : StateKey.SUB_PLAIN;
         try {
            renderer.submit(state, poseStack, target, camera);
         } finally {
            SubmitReplay.endRecord(state, poseStack);
         }
      } finally {
         if (timed || slot != null) {
            long ns = System.nanoTime() - t0;
            if (timed) {
               StateKey.noteSubmit(state, kind, ns);
            }
            if (slot != null) {
               ReplayRoute.submitted(slot, kind, ns);
            }
         }
         ReplayRoute.owner = outer;
      }
   }
}
