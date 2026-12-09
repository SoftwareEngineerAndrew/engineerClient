package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.resources.Identifier;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Records the blit vanilla's extractVignette issues while RetainedHudCache recomputes the vignette (once per tick/size key);
// the other frames replay it. Zero-alloc @WrapWithCondition (always draws). Kept out of HudRetainedCacheMixin, whose wraps
// are all hide routes (HudWaveCTest).
@Mixin(Hud.class)
abstract class HudVignetteRecordMixin {
   @WrapWithCondition(
      method = "extractVignette",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blit(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIFFIIIII)V")
   )
   private boolean aeterna$recordVignetteBlit(GuiGraphicsExtractor graphics, RenderPipeline pipeline, Identifier texture, int x, int y,
                                              float u, float v, int w, int h, int texW, int texH, int color) {
      if (RetainedHudCache.capturingVignette()) {
         RetainedHudCache.recordVignetteBlit(pipeline, texture, x, y, u, v, w, h, texW, texH, color);
      }
      return true;
   }
}
