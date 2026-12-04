package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import io.github.aeterna.gui.RetainedHudCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Prevents mid-frame dirty HUD layer flushes from prematurely recycling or closing pooled GUI vertex buffers;
 * the final end-of-frame {@code GuiRenderer.render()} runs {@code endFrame} normally.
 */
@Mixin(targets = "net.minecraft.client.renderer.StagedVertexBuffer$GpuBufferPool")
abstract class GpuBufferPoolHudMixin {
   @ModifyExpressionValue(method = "endFrame", at = @At(value = "INVOKE", target = "Ljava/util/List;isEmpty()Z"))
   private boolean aeterna$keepPoolWhileFlushingHud(boolean original) {
      return original || RetainedHudCache.isFlushing();
   }
}
