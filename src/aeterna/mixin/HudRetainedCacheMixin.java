package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import io.github.aeterna.gui.RetainedHudCache; import net.minecraft.client.DeltaTracker; import net.minecraft.client.gui.*; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(value = Hud.class, priority = 1100)
abstract class HudRetainedCacheMixin {
   @Inject(method = "extractRenderState", at = @At("HEAD")) private void aeterna$beginRetainedHud(GuiGraphicsExtractor g, DeltaTracker d, CallbackInfo ci) { if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) RetainedHudCache.beginMainHudFrame((Hud)(Object)this, g, d); }
   @Inject(method = "extractRenderState", at = @At("RETURN")) private void aeterna$endRetainedHud(GuiGraphicsExtractor g, DeltaTracker d, CallbackInfo ci) { if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) RetainedHudCache.endMainHudFrame(); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractCameraOverlays(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$liveCameraOverlays(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractCrosshair(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$liveCrosshair(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractHotbarAndDecorations(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$layerHotbarAndBars(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_HOTBAR_BARS) o.call(s, g, d);
      else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) RetainedHudCache.blitLayer(RetainedHudCache.LAYER_HOTBAR_BARS, g);
   }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractSleepOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$layerModHuds(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS) o.call(s, g, d);
      else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         g.nextStratum(); RetainedHudCache.blitLayer(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS, g);
         g.nextStratum(); com.engineerclient.hud.EngineerHudCache.drawOverlays(g);
         g.nextStratum(); RetainedHudCache.blitEngineerStaticLayer(g);
         g.nextStratum(); RetainedHudCache.blitEngineerSlowLayer(g);
         g.nextStratum(); RetainedHudCache.blitLayer(RetainedHudCache.LAYER_ENGINEER_HUDS, g);
      }
   }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractScoreboardSidebar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$layerStaticPackets(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) {
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) o.call(s, g, d);
      else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) { g.nextStratum(); RetainedHudCache.blitLayer(RetainedHudCache.LAYER_STATIC_PACKETS, g); }
   }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractEffects(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")) private void aeterna$staticEffects(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractBossOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")) private void aeterna$staticBossBar(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractDemoOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")) private void aeterna$staticDemo(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractOverlayMessage(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")) private void aeterna$staticOverlayMessage(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractTitle(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")) private void aeterna$staticTitle(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractChat(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")) private void aeterna$staticChat(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS) o.call(s, g, d); }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractTabList(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")) private void aeterna$liveTabList(Hud s, GuiGraphicsExtractor g, DeltaTracker d, Operation<Void> o) { if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) { if (RetainedHudCache.isActiveThisFrame()) g.nextStratum(); o.call(s, g, d); } }
   @WrapOperation(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractSubtitleOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Z)V")) private void aeterna$liveSubtitles(Hud s, GuiGraphicsExtractor g, boolean ui, Operation<Void> o) { if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) o.call(s, g, ui); }
}
