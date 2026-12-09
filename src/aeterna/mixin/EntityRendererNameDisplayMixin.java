package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import io.github.aeterna.Aeterna;
import io.github.aeterna.SubmitHolder;
import io.github.aeterna.SubmitReplay;
import io.github.aeterna.culling.NameTagVisibility;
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

   @Inject(method = "finalizeRenderState", at = @At("RETURN"))
   private void aeterna$markFreshState(Entity entity, EntityRenderState state, CallbackInfo ci) {
      if (state instanceof SubmitHolder holder) {
         holder.aeterna$setStaticPose(false);
         holder.aeterna$setResident(null);
         holder.aeterna$bumpPoseVersion();
         holder.aeterna$setBaseIsDiscrete(state.isDiscrete);
         int vis;
         if (state.nameTag == null || state.outlineColor != 0) {
            vis = NameTagVisibility.NAMETAG_VISIBLE;
         } else if (!NameTagVisibility.renderStateLosRead()) {
            // only reader (aeterna$cullNametagBehindWall) needs Render Engine + Instant Hide: no ray for a value never read
            vis = NameTagVisibility.NAMETAG_VISIBLE;
            NameTagVisibility.stateLosSkipped++;
         } else {
            net.minecraft.network.chat.Component starCheckName = entity.getCustomName() != null ? entity.getCustomName() : state.nameTag;
            vis = NameTagVisibility.nametagState(entity, starCheckName, Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(entity, starCheckName));
            NameTagVisibility.stateLosComputed++;
         }
         holder.aeterna$setNametagVisible(vis != NameTagVisibility.NAMETAG_HIDDEN);
         holder.aeterna$setNametagPartial(vis == NameTagVisibility.NAMETAG_PARTIAL);
      }
   }
}
