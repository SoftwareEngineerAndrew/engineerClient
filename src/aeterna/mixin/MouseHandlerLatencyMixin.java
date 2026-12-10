package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.mojang.blaze3d.platform.Window;
import io.github.aeterna.latency.CursorReleaseTimer;
import net.minecraft.client.MouseHandler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Times the one InputConstants.releaseMouse call per menu open (GUI Engine HUD "Cursor release"). Behaviour unchanged.
@Mixin(MouseHandler.class)
abstract class MouseHandlerLatencyMixin {
   @WrapOperation(
      method = "releaseMouse",
      at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/platform/InputConstants;releaseMouse(Lcom/mojang/blaze3d/platform/Window;DD)V")
   )
   private void aeterna$timeRelease(Window window, double x, double y, Operation<Void> original) {
      long t0 = System.nanoTime();
      original.call(window, x, y);
      CursorReleaseTimer.record(System.nanoTime() - t0);
   }
}
