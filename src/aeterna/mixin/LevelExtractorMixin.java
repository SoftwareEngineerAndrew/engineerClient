package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import io.github.aeterna.LevelSwapCoalescer;
import io.github.aeterna.MotionProbe;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.SubmitHolder;
import io.github.aeterna.culling.NameTagVisibility;
import io.github.aeterna.gpu.SodiumUniformPool;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
   // In 26.3, LevelExtractor.setLevel calls allChanged() -> SodiumWorldRenderer.reload() BEFORE Sodium's
   // @At("RETURN") hook calls SodiumWorldRenderer.setLevel(newLevel). Guard the whole call so SodiumWorldSwapMixin
   // cancels the pointless old-level reload.
   @WrapMethod(method = "setLevel")
   private void aeterna$guardLevelSwap(@Nullable ClientLevel level, Operation<Void> original) {
      if (LevelSwapCoalescer.defer((LevelExtractor)(Object)this, level)) {
         return;
      }
      SodiumUniformPool.enterLevelSwap();
      try {
         original.call(level);
      } finally {
         SodiumUniformPool.exitLevelSwap();
      }
   }
   // A frame rendered mid-packet-batch (handleLogin's loading screen) must extract the level the game now has.
   @Inject(method = "extract", at = @At("HEAD"))
   private void aeterna$applyDeferredLevel(net.minecraft.client.DeltaTracker delta, net.minecraft.client.Camera camera, float partialTick, CallbackInfo ci) {
      LevelSwapCoalescer.flush("extract");
   }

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
         // EntityCulling extractEntityRedir (renderNametagsThroughWalls) returns dummy state w/o EntityRenderer.finalizeRenderState:
         // enforce Instant Hide on it; don't cache it in RenderStateCache
         boolean visible;
         if (state.nameTag == null || state.outlineColor != 0) {
            visible = true;
         } else if (!NameTagVisibility.renderStateLosRead()) {
            visible = true;
            NameTagVisibility.stateLosSkipped++;
         } else {
            visible = NameTagVisibility.isEntityNametagVisible(entity, state.nameTag);
            NameTagVisibility.stateLosComputed++;
         }
         holder.aeterna$setNametagVisible(visible);
         return;
      }
      MotionProbe.drawn(entity, state, false);
      RenderStateCache.remember(entity, state, partialTick);
   }
}
