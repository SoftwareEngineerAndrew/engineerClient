package io.github.aeterna.mixin;
import io.github.aeterna.Aeterna; import net.minecraft.client.*; import net.minecraft.client.gui.*; import net.minecraft.client.gui.components.debug.DebugScreenEntries; import net.minecraft.client.renderer.RenderPipelines; import net.minecraft.resources.Identifier; import net.minecraft.world.level.GameType; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(Hud.class)
abstract class HudCrosshairMixin {
   @Shadow @Final private Minecraft minecraft;
   @Shadow @Final private static Identifier CROSSHAIR_SPRITE;

   @Inject(method = "extractCrosshair", at = @At("HEAD"), cancellable = true)
   private void aeterna$staticCrosshair(GuiGraphicsExtractor g, DeltaTracker dt, CallbackInfo ci) {
      if (!Aeterna.enabled || Aeterna.dynamicCrosshair || !this.minecraft.options.getCameraType().isFirstPerson() || this.minecraft.gameMode == null) return;
      if (this.minecraft.gameMode.getPlayerMode() == GameType.SPECTATOR || this.minecraft.debugEntries.isCurrentlyEnabled(DebugScreenEntries.THREE_DIMENSIONAL_CROSSHAIR)) return;
      g.nextStratum();
      g.blitSprite(RenderPipelines.GUI_TEXTURED, CROSSHAIR_SPRITE, (g.guiWidth() - 15) / 2, (g.guiHeight() - 15) / 2, 15, 15);
      ci.cancel();
   }
}
