package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import com.mojang.blaze3d.platform.Window; import io.github.aeterna.Aeterna; import io.github.aeterna.latency.VirtualGuiCursor; import net.minecraft.client.*; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(MouseHandler.class)
abstract class MouseHandlerLatencyMixin {
   @Shadow @Final private Minecraft minecraft;
   @Shadow private boolean mouseGrabbed;
   @Shadow private double xpos, ypos;

   @Inject(method = "releaseMouse", at = @At("HEAD"), cancellable = true)
   private void aeterna$instantReleaseMouse(CallbackInfo ci) {
      if (!Aeterna.enabled || !this.mouseGrabbed || !this.minecraft.isWindowActive() || !VirtualGuiCursor.shouldUseInstantOpen(this.minecraft.gui.screen())) return;
      this.mouseGrabbed = false;
      Window w = this.minecraft.getWindow();
      this.xpos = w.getScreenWidth() / 2.0; this.ypos = w.getScreenHeight() / 2.0;
      VirtualGuiCursor.beginDeferredOsRelease(w, this.xpos, this.ypos);
      ci.cancel();
   }

   @WrapOperation(method = "grabMouse", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/InputConstants;grabMouse(Lcom/mojang/blaze3d/platform/Window;DD)V"))
   private void aeterna$skipGrabIfDeferred(Window w, double x, double y, Operation<Void> orig) {
      if (VirtualGuiCursor.isDeferredOsRelease()) VirtualGuiCursor.exitToGrab(); else orig.call(w, x, y);
   }

   @Inject(method = "resyncMousePosition", at = @At("HEAD"), cancellable = true) private void aeterna$skipResyncWhenDeferred(CallbackInfo ci) { if (VirtualGuiCursor.isDeferredOsRelease()) ci.cancel(); }
   @Inject(method = "onMove", at = @At("HEAD"), cancellable = true) private void aeterna$skipOnMoveWhenDeferred(long h, double x, double y, double dx, double dy, CallbackInfo ci) { if (VirtualGuiCursor.isDeferredOsRelease()) ci.cancel(); }
}
