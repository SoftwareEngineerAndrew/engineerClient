package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.SDLEventHandler;
import com.mojang.blaze3d.systems.RenderSystem;
import io.github.aeterna.FrameWatch;
import io.github.aeterna.HookGuard;
import io.github.aeterna.prof.AeternaProfiler;
import io.github.aeterna.prof.DriverStats;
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

   // L20: the camera step GameRenderer.tick deferred runs here, after the entities (the player's pose) ticked this tick
   @Inject(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/multiplayer/ClientLevel;tickEntities()V", shift = At.Shift.AFTER))
   private void aeterna$cameraAfterEntities(CallbackInfo ci) {
      io.github.aeterna.latency.SameTickCamera.afterEntities();
   }

   // inside Minecraft.tick: a throw would crash the game (HookGuard); separate steps so one can't skip the other
   @Inject(method = "tick", at = @At("HEAD"))
   private void aeterna$noteTickStarted(CallbackInfo ci) {
      try {
         this.aeterna$tickStartNs = (FrameWatch.running() || AeternaProfiler.active) ? System.nanoTime() : 0L;
         io.github.aeterna.ClientTickClock.advance();
      } catch (Throwable t) {
         HookGuard.failed(HookGuard.TICK_START, t);
      }
   }

   @Inject(method = "tick", at = @At("RETURN"))
   private void aeterna$noteTickEnded(CallbackInfo ci) {
      try {
         net.minecraft.client.multiplayer.ClientLevel beLevel = ((Minecraft)(Object)this).level;
         io.github.aeterna.residency.BlockEntityFilter.tickLight(beLevel, beLevel != null ? beLevel.getGameTime() : 0L);
      } catch (Throwable t) {
         HookGuard.failed(HookGuard.TICK_BLOCK_ENTITY_LIGHT, t);
      }
      if (this.aeterna$tickStartNs != 0L) {
         try {
            long dt = System.nanoTime() - this.aeterna$tickStartNs;
            FrameWatch.recordTickNs(dt);
            AeternaProfiler.recordTickNs(dt);
            Minecraft self = (Minecraft)(Object)this;
            FrameWatch.updateTickContext(self);
            AeternaProfiler.updateTickContext(self);
         } catch (Throwable t) {
            HookGuard.failed(HookGuard.TICK_TIMING, t);
         } finally {
            this.aeterna$tickStartNs = 0L;
         }
      }
   }

   // renderFrame's first Util.getNanos is the frame start it keeps (pinned by TickPacketsTest)
   @ModifyExpressionValue(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Util;getNanos()J", ordinal = 0))
   private long aeterna$frameStart(long nanos) {
      io.github.aeterna.FrameClock.frameStarted();
      io.github.aeterna.latency.FramePerspective.beforeFrame((Minecraft)(Object)this);
      return nanos;
   }

   // L16: vanilla's F5 cycle shares FramePerspective's step (EC Camera's front skip inside the cycle, counted)
   @WrapOperation(method = "handleKeybinds", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/CameraType;cycle()Lnet/minecraft/client/CameraType;"))
   private net.minecraft.client.CameraType aeterna$cycleCamera(net.minecraft.client.CameraType type, Operation<net.minecraft.client.CameraType> original) {
      io.github.aeterna.latency.FramePerspective.tickApplied++;
      return io.github.aeterna.latency.FramePerspective.cycle(original.call(type));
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

   @Inject(method = "renderFrame", at = @At("RETURN"))
   private void aeterna$frameExit(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.FrameNesting.exit();
   }

   @Inject(method = "renderFrame", at = @At("HEAD"))
   private void aeterna$syncWindowFocusState(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.FrameNesting.enter();
      FrameWatch.newFrame();
      // before onFrameStart: a profiler window flushed there then holds whole frames (count, work and submits-per-frame bucket)
      if (DriverStats.on()) {
         DriverStats.onFrame();
      }
      AeternaProfiler.onFrameStart();
      io.github.aeterna.gpu.PackDisablerShaders.onFrameRendered();
      boolean active = this.isWindowActive();
      if (active != this.aeterna$lastWindowActive) {
         this.aeterna$lastWindowActive = active;
         AeternaProfiler.event("focus", active ? "gained" : "lost", false);
      }
   }

   @Inject(
      method = "renderFrame",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;update(Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$lateLatchMouseBeforeCamera(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.MouseLateLatch.beginPreview((Minecraft)(Object)this, renderLevel);
   }

   // the crosshair pick is gameplay (the next tick's attack / use / destroy target): real rotation only (MouseLateLatch.suspendForPick)
   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;pick(F)V"))
   private void aeterna$pickWithRealRotation(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.MouseLateLatch.suspendForPick();
   }

   @Inject(method = "renderFrame", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Minecraft;pick(F)V", shift = At.Shift.AFTER))
   private void aeterna$previewAfterPick(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.MouseLateLatch.resumeAfterPick();
   }

   @Inject(
      method = "renderFrame",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/GameRenderer;extract(Lnet/minecraft/client/DeltaTracker;Z)V", shift = At.Shift.AFTER)
   )
   private void aeterna$restoreMouseAfterExtract(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.MouseLateLatch.endPreview();
   }

   // Q15: after present, not after submit: the ~2 ms SDL release/warp no longer delays the first menu frame's present (measured
   // 1.96 ms late). With Polydium the present call only queues to its present thread, so this still runs right away. No present
   // (surface not acquired) falls through to the RETURN flush below, counted as fallbackFlushes.
   @Inject(
      method = "renderFrame",
      at = @At(value = "INVOKE", target = "Lcom/mojang/renderpearl/api/device/GpuSurface;present()V", shift = At.Shift.AFTER)
   )
   private void aeterna$flushCursorAfterPresent(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.InstantMenuCursor.flushIfDeferred(true);
   }

   @Inject(method = "renderFrame", at = @At("RETURN"))
   private void aeterna$endRenderFrame(boolean renderLevel, CallbackInfo ci) {
      io.github.aeterna.latency.MouseLateLatch.endPreview();
      io.github.aeterna.latency.InstantMenuCursor.flushIfDeferred(false);
      FrameWatch.recordPresentFromRenderDone();
   }
}
