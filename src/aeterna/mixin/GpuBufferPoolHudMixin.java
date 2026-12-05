package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.aeterna.gui.RetainedHudCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Mid-frame HUD flushes must not recycle pooled buffers; the end-of-frame render still does.
@Mixin(targets = "net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool")
abstract class GpuBufferPoolHudMixin {
   @ModifyExpressionValue(method = "endFrame", at = @At(value = "INVOKE", target = "Ljava/util/List;isEmpty()Z"))
   private boolean aeterna$keepPoolWhileFlushingHud(boolean original) {
      return original || RetainedHudCache.isFlushing();
   }
}
