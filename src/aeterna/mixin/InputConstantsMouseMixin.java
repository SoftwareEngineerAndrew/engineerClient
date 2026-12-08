package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import com.mojang.blaze3d.platform.InputConstants; import io.github.aeterna.Aeterna; import io.github.aeterna.latency.MouseModeState; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At;

@Mixin(InputConstants.class)
abstract class InputConstantsMouseMixin {
   @WrapOperation(method = {"grabMouse", "releaseMouse"}, at = @At(value = "INVOKE", target = "Lorg/lwjgl/sdl/SDLMouse;SDL_SetWindowRelativeMouseMode(JZ)Z"))
   private static boolean aeterna$dedupRelativeMouseMode(long handle, boolean enabled, Operation<Boolean> orig) {
      if (Aeterna.enabled && Aeterna.dedupMouseRelease && MouseModeState.shouldSkipSdlCall(handle, enabled)) return true;
      boolean ok = orig.call(handle, enabled);
      if (ok) MouseModeState.recordSdlMode(handle, enabled);
      return ok;
   }
}
