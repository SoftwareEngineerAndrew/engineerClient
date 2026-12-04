package io.github.aeterna.mixin;

import io.github.aeterna.Aeterna;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.debug.DebugScreenEntries;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.GameType;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
abstract class HudCrosshairMixin {
   @Shadow
   @Final
   private Minecraft minecraft;

   @Shadow
   @Final
   private static Identifier CROSSHAIR_SPRITE;

   @Inject(method = "extractCrosshair", at = @At("HEAD"), cancellable = true)
   private void aeterna$staticCrosshair(GuiGraphicsExtractor graphics, DeltaTracker deltaTracker, CallbackInfo ci) {
      if (!Aeterna.enabled || Aeterna.dynamicCrosshair) {
         return;
      }
      if (!this.minecraft.options.getCameraType().isFirstPerson() || this.minecraft.gameMode == null) {
         return;
      }
      if (this.minecraft.gameMode.getPlayerMode() == GameType.SPECTATOR) {
         return;
      }
      if (this.minecraft.debugEntries.isCurrentlyEnabled(DebugScreenEntries.THREE_DIMENSIONAL_CROSSHAIR)) {
         return;
      }
      graphics.nextStratum();
      graphics.blitSprite(
         RenderPipelines.GUI_TEXTURED,
         CROSSHAIR_SPRITE,
         (graphics.guiWidth() - 15) / 2,
         (graphics.guiHeight() - 15) / 2,
         15,
         15
      );
      ci.cancel();
   }
}
