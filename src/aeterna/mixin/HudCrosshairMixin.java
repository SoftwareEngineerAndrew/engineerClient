package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import io.github.aeterna.Aeterna;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.renderer.RenderPipelines;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

// Opt-in Solid Crosshair: only the crosshair sprite (first blitSprite in extractCrosshair, 26.3 javap) loses the inverting
// blend; vanilla's checks and the attack indicator are untouched.
@Mixin(Hud.class)
abstract class HudCrosshairMixin {
   @ModifyArg(
      method = "extractCrosshair",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/GuiGraphicsExtractor;blitSprite(Lcom/mojang/renderpearl/api/pipeline/RenderPipeline;Lnet/minecraft/resources/Identifier;IIII)V",
         ordinal = 0
      ),
      index = 0
   )
   private RenderPipeline aeterna$solidCrosshair(RenderPipeline pipeline) {
      return Aeterna.enabled && Aeterna.solidCrosshair ? RenderPipelines.GUI_TEXTURED : pipeline;
   }
}
