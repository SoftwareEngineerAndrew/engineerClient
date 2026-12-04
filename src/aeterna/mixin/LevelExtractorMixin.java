package io.github.aeterna.mixin;

import io.github.aeterna.MotionProbe;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.SubmitHolder;
import io.github.aeterna.culling.NameTagVisibility;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
   @Inject(method = "extractEntity", at = @At("HEAD"), cancellable = true)
   private void aeterna$reuse(Entity entity, float partialTick, CallbackInfoReturnable<EntityRenderState> cir) {
      EntityRenderState cached = RenderStateCache.reuse(entity, partialTick);
      if (cached != null) {
         MotionProbe.drawn(entity, cached, true);
         cir.setReturnValue(cached);
      }
   }

   @Inject(method = "extractEntity", at = @At("RETURN"))
   private void aeterna$remember(Entity entity, float partialTick, CallbackInfoReturnable<EntityRenderState> cir) {
      EntityRenderState state = (EntityRenderState)cir.getReturnValue();
      if (state instanceof SubmitHolder holder && !holder.aeterna$nametagChecked()) {
         // EntityCulling's extractEntityRedir (renderNametagsThroughWalls) returns a dummy state
         // without calling EntityRenderer.finalizeRenderState; enforce Instant Hide on it and do
         // not cache the stripped dummy state in RenderStateCache.
         holder.aeterna$setNametagVisible(
            state.nameTag == null || state.outlineColor != 0 || NameTagVisibility.isEntityNametagVisible(entity, state.nameTag)
         );
         return;
      }
      MotionProbe.drawn(entity, state, false);
      RenderStateCache.remember(entity, state, partialTick);
   }
}
