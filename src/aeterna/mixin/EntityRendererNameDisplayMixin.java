package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FreshStateMark;
import io.github.aeterna.SubmitHolder;
import io.github.aeterna.SubmitReplay;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.ModifyVariable;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
abstract class EntityRendererNameDisplayMixin {
   @Inject(
      method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V",
      at = @At("HEAD"),
      cancellable = true
   )
   private void aeterna$cullNametagBehindWall(
      EntityRenderState state, PoseStack poseStack, SubmitNodeCollector collector, CameraRenderState camera, int light, CallbackInfo ci
   ) {
      if (Aeterna.enabled
         && Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT
         && state.nameTag != null
         && state.outlineColor == 0
         && state instanceof SubmitHolder holder) {
         if (!holder.aeterna$nametagVisible()) {
            ci.cancel();
            return;
         }
         // Partially occluded -> depth-clipped only (seeThrough=false); fully visible -> entity's baseline isDiscrete.
         state.isDiscrete = holder.aeterna$nametagPartial() || holder.aeterna$baseIsDiscrete();
      }
   }

   @ModifyVariable(
      method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V",
      at = @At("HEAD"),
      ordinal = 0,
      argsOnly = true
   )
   private SubmitNodeCollector aeterna$liveNames(SubmitNodeCollector collector, @Local(argsOnly = true) PoseStack poseStack) {
      return SubmitReplay.redirectNameDisplay(collector, poseStack);
   }

   // = the end of finalizeRenderState (its only caller in 26.3, and nothing overrides it): no CallbackInfo per entity per frame.
   // RenderStateCache.refreshLive calls finalizeRenderState directly and marks there.
   @ModifyReturnValue(
      method = "createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
      at = @At("RETURN")
   )
   private EntityRenderState aeterna$markFreshState(EntityRenderState state, @Local(argsOnly = true) Entity entity) {
      FreshStateMark.mark(entity, state);
      return state;
   }
}
