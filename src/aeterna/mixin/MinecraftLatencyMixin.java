package io.github.aeterna.mixin;

import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.latency.MouseModeState;
import io.github.aeterna.latency.VirtualGuiCursor;
import net.minecraft.client.Minecraft;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Minecraft.class)
abstract class MinecraftLatencyMixin {
   @Shadow
   public abstract boolean isWindowActive();

   @Unique
   private boolean aeterna$lastWindowActive = true;

   @Inject(method = "tick", at = @At("HEAD"))
   private void aeterna$noteTickStarted(CallbackInfo ci) {
      SpatialVisibilityCache.noteTickRan();
   }

   @Inject(method = "renderFrame", at = @At("HEAD"))
   private void aeterna$syncWindowFocusState(boolean renderLevel, CallbackInfo ci) {
      boolean active = this.isWindowActive();
      if (active != this.aeterna$lastWindowActive) {
         this.aeterna$lastWindowActive = active;
         MouseModeState.reset();
         if (!active) {
            VirtualGuiCursor.forceReleaseIfDeferred();
         }
      }
      VirtualGuiCursor.tickDeferredRelease();
   }
}
