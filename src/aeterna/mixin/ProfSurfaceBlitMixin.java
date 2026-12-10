package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.commands.CommandEncoder;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.frontend.FrontendGpuSurface;
import io.github.aeterna.prof.AeternaProfiler;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// prof gpuPasses.SWAPCHAIN_BLIT: a GPU timestamp pair around the final copy into the swapchain image. It is recorded on the API
// encoder outside any render pass (blitFromTexture refuses to run inside one), the same encoder-level write GpuClock uses.
// Only while a prof session is active.
@Mixin(FrontendGpuSurface.class)
abstract class ProfSurfaceBlitMixin {
   @Inject(method = "blitFromTexture", at = @At("HEAD"), require = 0)
   private void aeterna$profBlitGpuBegin(CommandEncoder encoder, GpuTextureView view, CallbackInfo ci) {
      AeternaProfiler.onBlitBegin(encoder);
   }

   @Inject(method = "blitFromTexture", at = @At("RETURN"), require = 0)
   private void aeterna$profBlitGpuEnd(CommandEncoder encoder, GpuTextureView view, CallbackInfo ci) {
      AeternaProfiler.onBlitEnd(encoder);
   }
}
