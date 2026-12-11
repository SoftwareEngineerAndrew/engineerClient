package io.github.aeterna.mixin;

import com.mojang.blaze3d.platform.SDLEventHandler;
import io.github.aeterna.prof.GpuTimeline;
import org.lwjgl.sdl.SDL_Event;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// L1 (Q00c): every input event's own SDL timestamp, read at the head of vanilla's per-event handler (render thread, inside
// pollEvents). Read-only: the event and what vanilla does with it are untouched. Key repeats and releases are not presses.
@Mixin(SDLEventHandler.class)
abstract class ProfSdlInputMixin {
   @Inject(method = "handleMouseMotionEvent", at = @At("HEAD"))
   private void aeterna$move(SDL_Event event, CallbackInfo ci) {
      GpuTimeline.onInput(GpuTimeline.IN_MOVE, event.common().timestamp());
   }

   @Inject(method = "handleMouseButtonEvent", at = @At("HEAD"))
   private void aeterna$button(SDL_Event event, CallbackInfo ci) {
      if (event.button().down()) {
         GpuTimeline.onInput(GpuTimeline.IN_BUTTON, event.common().timestamp());
      }
   }

   @Inject(method = "handleKeyEvent", at = @At("HEAD"))
   private void aeterna$key(SDL_Event event, CallbackInfo ci) {
      if (event.key().down() && !event.key().repeat()) {
         GpuTimeline.onInput(GpuTimeline.IN_KEY, event.common().timestamp());
      }
   }
}
