package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// splits Hud.extractRenderState into 4 event-driven/capped offscreen layers; camera overlays, crosshair, tab, subtitles,
// live map markers, hands stay live. priority 1100 wraps outside Fabric HudMixin (1000) -> RootLayer callbacks gated by our routing
@Mixin(value = Hud.class, priority = 1100)
abstract class HudRetainedCacheMixin {
   @Inject(method = "extractRenderState", at = @At("HEAD"))
   private void aeterna$beginRetainedHud(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         RetainedHudCache.beginMainHudFrame((Hud)(Object)this, graphics, delta);
      }
   }

   @Inject(method = "extractRenderState", at = @At("RETURN"))
   private void aeterna$endRetainedHud(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         RetainedHudCache.endMainHudFrame();
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractCameraOverlays(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$liveCameraOverlays(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractCrosshair(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$liveCrosshair(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractHotbarAndDecorations(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$layerHotbarAndBars(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_HOTBAR_BARS) {
         original.call(self, graphics, delta);
      } else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         RetainedHudCache.blitLayer(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractSleepOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$layerModHuds(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS) {
         original.call(self, graphics, delta);
      } else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         graphics.nextStratum();
         RetainedHudCache.blitLayer(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS, graphics);
         graphics.nextStratum();
         com.engineerclient.hud.EngineerHudCache.drawOverlays(graphics);
         graphics.nextStratum();
         RetainedHudCache.blitEngineerStaticLayer(graphics);
         graphics.nextStratum();
         RetainedHudCache.blitEngineerSlowLayer(graphics);
         graphics.nextStratum();
         RetainedHudCache.blitLayer(RetainedHudCache.LAYER_ENGINEER_HUDS, graphics);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractScoreboardSidebar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$layerStaticPackets(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) {
         original.call(self, graphics, delta);
      } else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         graphics.nextStratum();
         RetainedHudCache.blitLayer(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractEffects(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticEffects(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractBossOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticBossBar(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractDemoOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticDemo(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractOverlayMessage(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticOverlayMessage(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractTitle(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticTitle(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractChat(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticChat(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractTabList(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$liveTabList(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         if (RetainedHudCache.isActiveThisFrame()) {
            graphics.nextStratum();
         }
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractSubtitleOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Z)V")
   )
   private void aeterna$liveSubtitles(Hud self, GuiGraphicsExtractor graphics, boolean inGameUi, Operation<Void> original) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         original.call(self, graphics, inGameUi);
      }
   }
}
