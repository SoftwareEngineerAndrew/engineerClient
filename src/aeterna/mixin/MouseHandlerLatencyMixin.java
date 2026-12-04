package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import io.github.aeterna.Aeterna;
import io.github.aeterna.latency.VirtualGuiCursor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseHandlerLatencyMixin {
   @Shadow
   @Final
   private Minecraft minecraft;

   @Shadow
   private boolean mouseGrabbed;

   @Shadow
   private double xpos;

   @Shadow
   private double ypos;

   @Inject(method = "releaseMouse", at = @At("HEAD"), cancellable = true)
   private void aeterna$instantReleaseMouse(CallbackInfo ci) {
      if (!Aeterna.enabled || !this.mouseGrabbed || !this.minecraft.isWindowActive()) {
         return;
      }
      var screen = this.minecraft.gui.screen();
      if (VirtualGuiCursor.shouldUseInstantOpen(screen)) {
         this.mouseGrabbed = false;
         Window window = this.minecraft.getWindow();
         this.xpos = window.getScreenWidth() / 2.0;
         this.ypos = window.getScreenHeight() / 2.0;
         VirtualGuiCursor.beginDeferredOsRelease(window, this.xpos, this.ypos);
         ci.cancel();
      }
   }

   @WrapOperation(
      method = "grabMouse",
      at = @At(
         value = "INVOKE",
         target = "Lcom/mojang/blaze3d/platform/InputConstants;grabMouse(Lcom/mojang/blaze3d/platform/Window;DD)V"
      )
   )
   private void aeterna$skipGrabIfDeferred(Window window, double x, double y, Operation<Void> original) {
      if (VirtualGuiCursor.isDeferredOsRelease()) {
         VirtualGuiCursor.exitToGrab();
         return;
      }
      original.call(window, x, y);
   }

   @Inject(method = "resyncMousePosition", at = @At("HEAD"), cancellable = true)
   private void aeterna$skipResyncWhenDeferred(CallbackInfo ci) {
      if (VirtualGuiCursor.isDeferredOsRelease()) {
         ci.cancel();
      }
   }

   @Inject(method = "onMove", at = @At("HEAD"), cancellable = true)
   private void aeterna$skipOnMoveWhenDeferred(long windowHandle, double x, double y, double dx, double dy, CallbackInfo ci) {
      if (VirtualGuiCursor.isDeferredOsRelease()) {
         ci.cancel();
      }
   }
}
