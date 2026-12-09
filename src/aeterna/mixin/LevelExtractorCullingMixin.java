package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.culling.SpatialVisibilityCache;
import net.minecraft.client.Camera;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorCullingMixin {
   @Shadow
   private @Nullable ClientLevel level;

   @Shadow
   public abstract boolean isEntityVisible(Entity entity, Frustum frustum, double x, double y, double z, float distScaling, long gameTime);

   @Inject(method = "extractVisibleEntities", at = @At("HEAD"))
   private void aeterna$beginSpatialExtract(
      Camera camera, Frustum frustum, DeltaTracker deltaTracker, LevelRenderState renderState, CallbackInfo ci
   ) {
      if (this.level != null) {
         SpatialVisibilityCache.beginExtract(this.level, camera, frustum);
      }
   }

   // Zero-alloc per-frame pre-filter: the loop only ever sees entities our fast path could not decide. Off = vanilla's list.
   @ModifyExpressionValue(
      method = "extractVisibleEntities",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;entitiesForRendering()Ljava/lang/Iterable;")
   )
   private Iterable<Entity> aeterna$prefilterEntities(
      Iterable<Entity> all, @Local(argsOnly = true) Camera camera, @Local(argsOnly = true) Frustum frustum
   ) {
      if (!SpatialVisibilityCache.prefilterActive()) {
         return all;
      }
      net.minecraft.world.phys.Vec3 cam = camera.position();
      return SpatialVisibilityCache.filterEntities(all, frustum, cam.x(), cam.y(), cam.z());
   }
}
