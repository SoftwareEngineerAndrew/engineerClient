package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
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

   @WrapOperation(
      method = "extractVisibleEntities",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z"
      )
   )
   private boolean aeterna$fastEntityVisible(
      LevelExtractor self,
      Entity entity,
      Frustum frustum,
      double camX,
      double camY,
      double camZ,
      float distScaling,
      long gameTime,
      Operation<Boolean> original
   ) {
      if (com.engineerclient.culling.EntityCulling.cullsEntity(entity)) {
         return false;
      }
      int decision = SpatialVisibilityCache.tryFastVisibility(entity, frustum, camX, camY, camZ);
      if (decision != SpatialVisibilityCache.DECISION_FALLBACK) {
         return decision == SpatialVisibilityCache.DECISION_SHOW_VANILLA;
      }
      return original.call(self, entity, frustum, camX, camY, camZ, distScaling, gameTime);
   }
}
