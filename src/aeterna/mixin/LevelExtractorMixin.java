package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.LevelSwapCoalescer;
import io.github.aeterna.MotionProbe;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.SubmitHolder;
import io.github.aeterna.culling.NameTagVisibility;
import io.github.aeterna.gpu.SodiumUniformPool;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.extract.LevelExtractor;
import net.minecraft.world.entity.Entity;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.Redirect;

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
   @Inject(method = "allChanged", at = @At("HEAD"))
   private void aeterna$countAllChanged(CallbackInfo ci) {
      SodiumUniformPool.allChangedCalls++;
   }

   // A frame rendered mid-packet-batch (handleLogin's loading screen) must extract the level the game now has.
   @Inject(method = "extract", at = @At("HEAD"))
   private void aeterna$applyDeferredLevel(net.minecraft.client.DeltaTracker delta, net.minecraft.client.Camera camera, float partialTick, CallbackInfo ci) {
      LevelSwapCoalescer.flush("extract");
   }

   // Zero-alloc entity extraction hooks (were a cancellable HEAD @Inject + a RETURN @Inject: a CallbackInfoReturnable per entity per
   // frame). The redirect replaces only the dispatcher call inside LevelExtractor.extractEntity (no other mod targets it; EntityCulling
   // cancels at HEAD instead, which skips this call exactly like it skipped the old HEAD reuse); the return hook keeps the old RETURN
   // semantics: remember fresh states, enforce Instant Hide on EntityCulling's dummy states, leave reused states alone.
   @Unique
   private static boolean aeterna$reused;

   @Redirect(
      method = "extractEntity",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;"
      )
   )
   private EntityRenderState aeterna$reuseOrExtract(EntityRenderDispatcher dispatcher, Entity entity, float partialTick) {
      EntityRenderState cached = RenderStateCache.reuse(entity, partialTick);
      if (cached != null) {
         io.github.aeterna.MobInterpolation.onAfterExtract(entity, cached, partialTick, System.nanoTime());
         io.github.aeterna.latency.DeathClock.onAfterExtract(entity, cached);
         MotionProbe.drawn(entity, cached, true);
         aeterna$reused = true;
         return cached;
      }
      EntityRenderState extracted = dispatcher.extractEntity(entity, partialTick);
      io.github.aeterna.MobInterpolation.onAfterExtract(entity, extracted, partialTick, System.nanoTime());
      io.github.aeterna.latency.DeathClock.onAfterExtract(entity, extracted);
      return extracted;
   }

   @ModifyReturnValue(method = "extractEntity", at = @At("RETURN"))
   private EntityRenderState aeterna$remember(EntityRenderState state, @Local(argsOnly = true) Entity entity, @Local(argsOnly = true) float partialTick) {
      if (aeterna$reused) {
         aeterna$reused = false;
         return state;
      }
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
         return state;
      }
      MotionProbe.drawn(entity, state, false);
      RenderStateCache.remember(entity, state, partialTick);
      return state;
   }
}
