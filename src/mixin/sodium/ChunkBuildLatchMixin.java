package com.engineerclient.mixin.sodium;

import com.engineerclient.performance.ChunkBuildLatch;
import com.engineerclient.performance.ChunkBuildState;
import com.engineerclient.performance.LatchAccess;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import java.util.ArrayList;
import net.minecraft.client.Camera;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.client.renderer.state.level.LevelRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;

// Late-latch site (C1-1) in LevelExtractor.extract: right before block-entity extraction (after entity extraction, which the
// build hides behind). Entities the visibility test dropped while a latch was armed are recorded; after the latch, the ones
// whose test read a section it changed are tested again and extracted as vanilla would have. Both hooks are one flag read
// unless a latch is armed.
@Mixin(value = LevelExtractor.class, remap = false)
public abstract class ChunkBuildLatchMixin {
   @Shadow(remap = false)
   public abstract boolean isEntityVisible(Entity entity, Frustum frustum, double camX, double camY, double camZ, float partialTicks, long fade);

   @Shadow(remap = false)
   private EntityRenderState extractEntity(Entity entity, float partialTicks) {
      return null;
   }

   @ModifyExpressionValue(
      method = "extractVisibleEntities",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z"
      ),
      remap = false
   )
   private boolean ec$recordCulled(
      boolean visible, @Local Entity entity, @Local(argsOnly = true) Frustum frustum, @Local(ordinal = 0) double x,
      @Local(ordinal = 1) double y, @Local(ordinal = 2) double z, @Local float partial, @Local long fade
   ) {
      if (!visible && ChunkBuildState.anyArmed) {
         ChunkBuildLatch.recordCulled(entity, partial, frustum, x, y, z, fade);
      }
      return visible;
   }

   @WrapWithCondition(
      method = "extract",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;extractVisibleBlockEntities(Lnet/minecraft/client/Camera;FLnet/minecraft/client/renderer/state/level/LevelRenderState;)V"
      ),
      remap = false
   )
   private boolean ec$latch(LevelExtractor self, Camera camera, float partialTicks, LevelRenderState state) {
      if (ChunkBuildState.anyArmed) {
         LatchAccess latch = ChunkBuildLatch.run(ChunkBuildState.SITE_EXTRACT);
         if (latch != null && latch.ec$latchFlippedCount() > 0 && !ChunkBuildLatch.CULLED.isEmpty()) {
            this.ec$recheck(latch, camera, state);
         }
         ChunkBuildLatch.clearCulled();
      }
      return true;
   }

   // LevelExtractor.extractVisibleEntities' body after a passed visibility test, for the entities the latch may have made visible
   @org.spongepowered.asm.mixin.Unique
   private void ec$recheck(LatchAccess latch, Camera camera, LevelRenderState state) {
      ArrayList<Entity> culled = ChunkBuildLatch.CULLED;
      Frustum frustum = ChunkBuildLatch.frustum;
      if (frustum == null) {
         return;
      }
      ChunkBuildState.recheckFrames++;
      Entity cameraEntity = camera.entity();
      for (int i = 0, n = culled.size(); i < n; i++) {
         Entity e = culled.get(i);
         float partial = ChunkBuildLatch.partial(i);
         if (!ChunkBuildLatch.touches(latch, e, partial)) {
            continue;
         }
         ChunkBuildState.recheckCandidates++;
         if (!this.isEntityVisible(e, frustum, ChunkBuildLatch.camX, ChunkBuildLatch.camY, ChunkBuildLatch.camZ, partial, ChunkBuildLatch.fadeMs)) {
            continue;
         }
         if (e == cameraEntity && !camera.isDetached() && !(cameraEntity instanceof LivingEntity living && living.isSleeping())) {
            continue;
         }
         if (e instanceof LocalPlayer && cameraEntity != e) {
            continue;
         }
         if (e.tickCount == 0) {
            e.xOld = e.getX();
            e.yOld = e.getY();
            e.zOld = e.getZ();
         }
         state.entityRenderStates.add(this.extractEntity(e, partial));
         ChunkBuildState.recheckRecovered++;
      }
      state.lastEntityRenderStateCount = state.entityRenderStates.size();
   }
}
