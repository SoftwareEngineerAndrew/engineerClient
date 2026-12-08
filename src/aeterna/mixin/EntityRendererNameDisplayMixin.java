package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.sugar.Local; import com.mojang.blaze3d.vertex.PoseStack; import io.github.aeterna.*; import io.github.aeterna.culling.NameTagVisibility; import net.minecraft.client.renderer.SubmitNodeCollector; import net.minecraft.client.renderer.entity.EntityRenderer; import net.minecraft.client.renderer.entity.state.EntityRenderState; import net.minecraft.client.renderer.state.level.CameraRenderState; import net.minecraft.network.chat.Component; import net.minecraft.world.entity.Entity; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(EntityRenderer.class)
abstract class EntityRendererNameDisplayMixin {
   @Inject(method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V", at = @At("HEAD"), cancellable = true)
   private void aeterna$cullNametagBehindWall(EntityRenderState s, PoseStack ps, SubmitNodeCollector col, CameraRenderState cam, int l, CallbackInfo ci) {
      if (Aeterna.enabled && Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT && s.nameTag != null && s.outlineColor == 0 && s instanceof SubmitHolder h) {
         if (!h.aeterna$nametagVisible()) { ci.cancel(); return; }
         s.isDiscrete = h.aeterna$nametagPartial() || h.aeterna$baseIsDiscrete();
      }
   }

   @ModifyVariable(method = "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V", at = @At("HEAD"), ordinal = 0, argsOnly = true)
   private SubmitNodeCollector aeterna$liveNames(SubmitNodeCollector col, @Local(argsOnly = true) PoseStack ps) { return SubmitReplay.redirectNameDisplay(col, ps); }

   @Inject(method = "finalizeRenderState", at = @At("RETURN"))
   private void aeterna$markFreshState(Entity e, EntityRenderState s, CallbackInfo ci) {
      if (!(s instanceof SubmitHolder h)) return;
      h.aeterna$setStaticPose(false); h.aeterna$setResident(null); h.aeterna$bumpPoseVersion(); h.aeterna$setBaseIsDiscrete(s.isDiscrete);
      Component star = e.getCustomName() != null ? e.getCustomName() : s.nameTag;
      int vis = s.nameTag == null || s.outlineColor != 0 ? NameTagVisibility.NAMETAG_VISIBLE
         : NameTagVisibility.nametagState(e, star, Aeterna.alwaysShowStarredThroughWalls && NameTagVisibility.isStarredEntity(e, star));
      h.aeterna$setNametagVisible(vis != NameTagVisibility.NAMETAG_HIDDEN);
      h.aeterna$setNametagPartial(vis == NameTagVisibility.NAMETAG_PARTIAL);
   }
}
