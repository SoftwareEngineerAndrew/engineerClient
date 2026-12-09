package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.SDLEventHandler;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.aeterna.FrameWatch;
import io.github.aeterna.culling.SpatialVisibilityCache;
import io.github.aeterna.latency.MouseModeState;
import io.github.aeterna.latency.VirtualGuiCursor;
import io.github.aeterna.prof.AeternaProfiler;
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

   @Unique
   private long aeterna$tickStartNs;

   @Inject(method = "tick", at = @At("HEAD"))
   private void aeterna$noteTickStarted(CallbackInfo ci) {
      this.aeterna$tickStartNs = (FrameWatch.running() || AeternaProfiler.active) ? System.nanoTime() : 0L;
      SpatialVisibilityCache.noteTickRan();
   }

   @Inject(method = "tick", at = @At("RETURN"))
   private void aeterna$noteTickEnded(CallbackInfo ci) {
      net.minecraft.client.multiplayer.ClientLevel beLevel = ((Minecraft)(Object)this).level;
      io.github.aeterna.residency.BlockEntityFilter.tickLight(beLevel, beLevel != null ? beLevel.getGameTime() : 0L);
      if (this.aeterna$tickStartNs != 0L) {
         long dt = System.nanoTime() - this.aeterna$tickStartNs;
         FrameWatch.recordTickNs(dt);
         AeternaProfiler.recordTickNs(dt);
         this.aeterna$tickStartNs = 0L;
         Minecraft self = (Minecraft)(Object)this;
         FrameWatch.updateTickContext(self);
         AeternaProfiler.updateTickContext(self);
      }
   }

   @WrapOperation(
      method = "run()V",
      at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;pollEvents(Lcom/mojang/blaze3d/platform/SDLEventHandler;)V")
   )
   private void aeterna$profPollEvents(SDLEventHandler handler, Operation<Void> original) {
      if (!AeternaProfiler.active) {
         original.call(handler);
         return;
      }
      long t0 = System.nanoTime();
      try {
         original.call(handler);
      } finally {
         AeternaProfiler.recordPollEventsNs(System.nanoTime() - t0);
      }
   }

   @Inject(method = "renderFrame", at = @At("HEAD"))
   private void aeterna$syncWindowFocusState(boolean renderLevel, CallbackInfo ci) {
      FrameWatch.newFrame();
      AeternaProfiler.onFrameStart();
      boolean active = this.isWindowActive();
      if (active != this.aeterna$lastWindowActive) {
         this.aeterna$lastWindowActive = active;
         AeternaProfiler.event("focus", active ? "gained" : "lost", false);
         MouseModeState.reset();
         if (!active) {
            VirtualGuiCursor.forceReleaseIfDeferred();
         }
      }
      VirtualGuiCursor.tickDeferredRelease();
   }

   @Inject(method = "renderFrame", at = @At("RETURN"))
   private void aeterna$endRenderFrame(boolean renderLevel, CallbackInfo ci) {
      FrameWatch.recordPresentFromRenderDone();
   }
}
