package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.gpu.SodiumUniformPool;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Pseudo;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Coalesces the redundant SodiumWorldRenderer.reload() immediately triggered by LevelRenderer.setLevel() -> invalidateCompiledGeometry()
// on the exact same transition so world swaps don't tear down & rebuild terrain buffers twice in a row.
@Pseudo
@Mixin(targets = "net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer", remap = false)
abstract class SodiumWorldSwapMixin {
   @Unique
   private static final long AETERNA$COALESCE_WINDOW_NS = 250_000_000L;

   @Shadow
   private ClientLevel level;

   @Unique
   private @Nullable ClientLevel aeterna$pendingCoalesceLevel;

   @Unique
   private long aeterna$pendingCoalesceNs;

   @Unique
   private int aeterna$pendingRenderDist = -1;

   @Unique
   private int aeterna$pendingEpoch = -1;

   @Inject(method = "setLevel(Lnet/minecraft/client/multiplayer/ClientLevel;)V", at = @At("RETURN"), remap = false)
   private void aeterna$noteLevelSet(ClientLevel newLevel, CallbackInfo ci) {
      if (newLevel != null && this.level == newLevel) {
         this.aeterna$pendingCoalesceLevel = newLevel;
         this.aeterna$pendingCoalesceNs = System.nanoTime();
         this.aeterna$pendingRenderDist = Minecraft.getInstance().options.getEffectiveRenderDistance();
         this.aeterna$pendingEpoch = RenderStateCache.currentEpoch();
      } else {
         this.aeterna$pendingCoalesceLevel = null;
      }
   }

   @Inject(method = "reload()V", at = @At("HEAD"), cancellable = true, remap = false)
   private void aeterna$coalesceImmediateReload(CallbackInfo ci) {
      // Skip reload() triggered by LevelExtractor.setLevel() -> allChanged() before Sodium's @RETURN setLevel() runs.
      if (Aeterna.enabled && SodiumUniformPool.isInLevelSwap()) {
         ci.cancel();
         return;
      }
      ClientLevel pending = this.aeterna$pendingCoalesceLevel;
      this.aeterna$pendingCoalesceLevel = null;
      if (Aeterna.enabled
         && pending != null
         && pending == this.level
         && Minecraft.getInstance().options.getEffectiveRenderDistance() == this.aeterna$pendingRenderDist
         && RenderStateCache.currentEpoch() == this.aeterna$pendingEpoch
         && (System.nanoTime() - this.aeterna$pendingCoalesceNs) < AETERNA$COALESCE_WINDOW_NS) {
         ci.cancel();
      }
   }
}
