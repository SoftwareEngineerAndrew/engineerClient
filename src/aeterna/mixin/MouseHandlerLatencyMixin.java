package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import io.github.aeterna.Aeterna;
import io.github.aeterna.latency.CursorReleaseTimer;
import io.github.aeterna.latency.InstantMenuCursor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Wraps strictly inside ADM MouseHandlerMixin (priority 1000) so No-Cursor-Reset's beforeX/beforeY target coordinates
// are preserved intact. Times or defers SDL InputConstants.releaseMouse until right after that frame's GPU submit.
@Mixin(value = MouseHandler.class, priority = 900)
abstract class MouseHandlerLatencyMixin {
   @Shadow
   @Final
   private Minecraft minecraft;

   @Shadow
   private boolean mouseGrabbed;

   @Shadow
   private boolean ignoreFirstMove;

   @Shadow
   private double xpos;

   @Shadow
   private double ypos;

   @Shadow
   private double accumulatedDX;

   @Shadow
   private double accumulatedDY;

   @WrapOperation(
      method = "releaseMouse",
      at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/InputConstants;releaseMouse(Lcom/mojang/blaze3d/platform/Window;DD)V")
   )
   private void aeterna$timeRelease(Window window, double x, double y, Operation<Void> original) {
      if (Aeterna.enabled && InstantMenuCursor.enabled && this.minecraft.isWindowActive()) {
         InstantMenuCursor.beginDefer(window, x, y);
         return;
      }
      long t0 = System.nanoTime();
      original.call(window, x, y);
      CursorReleaseTimer.record(System.nanoTime() - t0);
   }

   @Inject(method = "grabMouse", at = @At("HEAD"))
   private void aeterna$cancelDeferredReleaseOnGrab(CallbackInfo ci) {
      InstantMenuCursor.cancelOnGrab();
   }

   @Inject(method = "resyncMousePosition", at = @At("HEAD"), cancellable = true)
   private void aeterna$skipResyncWhileDeferred(CallbackInfo ci) {
      if (InstantMenuCursor.isDeferred()) {
         ci.cancel();
      }
   }

   // While SDL relative mode exit is deferred until submit, event.x/y stay pinned by SDL3 while xrel/yrel (dx, dy) carry
   // exact relative deltas. Apply those deltas straight to xpos/ypos + accumulatedDX/Y and update the deferred warp target.
   @Inject(method = "onMove", at = @At("HEAD"), cancellable = true)
   private void aeterna$applyRelativeMotionWhileDeferred(long windowHandle, double x, double y, double dx, double dy, CallbackInfo ci) {
      if (!InstantMenuCursor.isDeferred()) {
         return;
      }
      Window window = this.minecraft.getWindow();
      if (windowHandle == 0L || windowHandle != window.handle()) {
         ci.cancel();
         return;
      }
      if (this.ignoreFirstMove) {
         this.ignoreFirstMove = false;
         ci.cancel();
         return;
      }
      if (this.minecraft.isWindowActive() && !this.mouseGrabbed) {
         double nx = InstantMenuCursor.clampCoord(this.xpos + dx, window.getScreenWidth());
         double ny = InstantMenuCursor.clampCoord(this.ypos + dy, window.getScreenHeight());
         this.accumulatedDX += nx - this.xpos;
         this.accumulatedDY += ny - this.ypos;
         this.xpos = nx;
         this.ypos = ny;
         InstantMenuCursor.updatePosition(nx, ny);
      }
      ci.cancel();
   }
}
