package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.gui.HotbarLiveSlots;
import io.github.aeterna.gui.HudRegistryScan;
import io.github.aeterna.gui.HudWaveStats;
import io.github.aeterna.gui.RetainedHudCache;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.PlayerTabOverlay;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.Scoreboard;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.Redirect;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// splits Hud.extractRenderState into retained offscreen layers; camera overlays, crosshair, subtitles, live map markers stay
// live; tab list is its own retained layer drawn live above the composite. Effects and the boss bar are captured with the
// hotbar layer (consecutive in vanilla's order, before the sleep overlay). priority 1100 wraps outside Fabric HudMixin (1000) -> RootLayer callbacks gated by our routing.
// Hide routing: while POV Previews covers the screen (Mod HUDs), each vanilla element except titles/subtitles is replaced
// by "only the mod elements Fabric attached to its root" (RetainedHudCache.povHidesVanilla, part of the layer keys).
@Mixin(value = Hud.class, priority = 1100)
abstract class HudRetainedCacheMixin {
   @Inject(method = "extractRenderState", at = @At("HEAD"))
   private void aeterna$beginRetainedHud(GuiGraphicsExtractor graphics, DeltaTracker delta, CallbackInfo ci) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         // before the retained HUD's keys: a popup started this frame is in this frame's keys (L04)
         io.github.aeterna.latency.ItemNamePopup.beforeHud((Hud)(Object)this, net.minecraft.client.Minecraft.getInstance());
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
         if (RetainedHudCache.povHidesVanilla()) {
            HudRegistryScan.extractAttachedOnly(HudRegistryScan.MISC_OVERLAYS, graphics, delta);
         } else if (RetainedHudCache.cameraFastPath()) {
            RetainedHudCache.extractCameraFast(self, graphics, delta);
         } else {
            HudWaveStats.inc(HudWaveStats.CAMERA_FULL_FRAMES);
            original.call(self, graphics, delta);
         }
      }
   }

   // vanilla extractCameraOverlays allocates EquipmentSlot.values() every frame it runs (javap: invokestatic values() in it)
   @Redirect(
      method = "extractCameraOverlays",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/EquipmentSlot;values()[Lnet/minecraft/world/entity/EquipmentSlot;")
   )
   private EquipmentSlot[] aeterna$sharedEquipmentSlots() {
      return RetainedHudCache.equipmentSlots();
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractCrosshair(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$liveCrosshair(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         if (RetainedHudCache.povHidesVanilla()) {
            HudRegistryScan.extractAttachedOnly(HudRegistryScan.CROSSHAIR, graphics, delta);
         } else {
            original.call(self, graphics, delta);
         }
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractHotbarAndDecorations(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$layerHotbarAndBars(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_HOTBAR_BARS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_HOTBAR_BARS || pass) {
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
         }
         // Q17: elements of extractHotbarAndDecorations outside its sub-unit calls (Fabric attachments around the group) are U_HOTBAR
         io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         try {
            if (RetainedHudCache.povHidesVanilla()) {
               HudRegistryScan.extractAttachedOnly(HudRegistryScan.HOTBAR_GROUP, graphics, delta);
            } else {
               original.call(self, graphics, delta);
            }
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
            }
         }
      } else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         RetainedHudCache.blitLayer(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
         HotbarLiveSlots.drawLive(self, graphics, delta);
      }
   }

   // Hud.extractItemHotbar's three extractSlot calls (9 slots + offhand, seed = slot + 1): slots drawn live are left out of
   // the hotbar capture; every slot drawn is measured (animated item?, bounds) to pick the next frame's live slots.
   @WrapOperation(
      method = "extractItemHotbar",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/Hud;extractSlot(Lnet/minecraft/client/gui/GuiGraphicsExtractor;IILnet/minecraft/client/DeltaTracker;Lnet/minecraft/world/entity/player/Player;Lnet/minecraft/world/item/ItemStack;I)V"
      )
   )
   private void aeterna$liveSlot(
      Hud self, GuiGraphicsExtractor graphics, int x, int y, DeltaTracker delta, Player player, ItemStack stack, int seed, Operation<Void> original
   ) {
      int capturing = RetainedHudCache.capturingLayer();
      if (capturing == RetainedHudCache.LAYER_HOTBAR_BARS) {
         if (HotbarLiveSlots.skipInCapture(graphics, x, y, seed)) {
            return;
         }
         HotbarLiveSlots.beginMeasure(graphics);
         try {
            original.call(self, graphics, x, y, delta, player, stack, seed);
         } finally {
            HotbarLiveSlots.endMeasure(graphics, seed, x, y);
         }
      } else if (capturing == RetainedHudCache.LAYER_NONE && RetainedHudCache.passLive(RetainedHudCache.LAYER_HOTBAR_BARS)) {
         RetainedHudCache.passSlotBegin(graphics);
         try {
            original.call(self, graphics, x, y, delta, player, stack, seed);
         } finally {
            RetainedHudCache.passSlotEnd(graphics, x, y, seed, stack);
         }
      } else {
         original.call(self, graphics, x, y, delta, player, stack, seed);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractSleepOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$layerModHuds(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (!RetainedHudCache.isActiveThisFrame()) {
         aeterna$sleepSlot(self, graphics, delta, original);
         if (!adm.kit.HudEngine.INSTANCE.getEditing()) {
            float d = delta.getGameTimeDeltaPartialTick(false);
            adm.ec.features.ModuleManager.INSTANCE.renderForCache(graphics, d, com.engineerclient.hud.EngineerHudCache.TIER_STATIC);
            adm.ec.features.ModuleManager.INSTANCE.renderForCache(graphics, d, com.engineerclient.hud.EngineerHudCache.TIER_SLOW);
            adm.ec.features.ModuleManager.INSTANCE.renderForCache(graphics, d, com.engineerclient.hud.EngineerHudCache.TIER_FAST);
         }
      } else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS) {
         aeterna$sleepSlot(self, graphics, delta, original);
      } else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         if (RetainedHudCache.passLive(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS)) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS, graphics);
            try {
               aeterna$sleepSlot(self, graphics, delta, original);
            } finally {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS, graphics);
            }
         } else {
            // a stratum is opened only when something is queued into it (each nextStratum allocates a GuiRenderState node)
            boolean third = RetainedHudCache.willBlitLayer(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS);
            RetainedHudCache.stratumIf(graphics, third);
            if (third) {
               RetainedHudCache.blitLayer(RetainedHudCache.LAYER_THIRD_PARTY_MOD_HUDS, graphics);
            }
         }
         boolean overlays = !HudWaveStats.zeroAllocFrame || com.engineerclient.hud.EngineerHudCache.willDrawOverlays();
         RetainedHudCache.stratumIf(graphics, overlays);
         if (overlays) {
            com.engineerclient.hud.EngineerHudCache.drawOverlays(graphics);
         }
         if (RetainedHudCache.passEngineerLive(com.engineerclient.hud.EngineerHudCache.TIER_STATIC)) {
            RetainedHudCache.passEngineer(com.engineerclient.hud.EngineerHudCache.TIER_STATIC, graphics, delta);
         } else {
            boolean engStatic = RetainedHudCache.willBlitEngineerStatic();
            RetainedHudCache.stratumIf(graphics, engStatic);
            if (engStatic) {
               RetainedHudCache.blitEngineerStaticLayer(graphics);
            }
         }
         if (RetainedHudCache.passEngineerLive(com.engineerclient.hud.EngineerHudCache.TIER_SLOW)) {
            RetainedHudCache.passEngineer(com.engineerclient.hud.EngineerHudCache.TIER_SLOW, graphics, delta);
         } else {
            boolean engSlow = RetainedHudCache.willBlitEngineerSlow();
            RetainedHudCache.stratumIf(graphics, engSlow);
            if (engSlow) {
               RetainedHudCache.blitEngineerSlowLayer(graphics);
            }
         }
         if (RetainedHudCache.passEngineerLive(com.engineerclient.hud.EngineerHudCache.TIER_FAST)) {
            RetainedHudCache.passEngineer(com.engineerclient.hud.EngineerHudCache.TIER_FAST, graphics, delta);
         } else {
            RetainedHudCache.stratumIf(graphics, RetainedHudCache.willBlitLayer(RetainedHudCache.LAYER_ENGINEER_HUDS));
         }
         // always called: also draws the live Dungeon Map markers (they open their own stratum)
         RetainedHudCache.blitLayer(RetainedHudCache.LAYER_ENGINEER_HUDS, graphics);
      }
   }

   private static void aeterna$sleepSlot(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (RetainedHudCache.povHidesVanilla()) {
         HudRegistryScan.extractAttachedOnly(HudRegistryScan.SLEEP, graphics, delta);
      } else {
         original.call(self, graphics, delta);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractScoreboardSidebar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$layerStaticPackets(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_STATIC_PACKETS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS || pass) {
         if (!io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_SCOREBOARD)) {
            return;
         }
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
         }
         try {
            if (RetainedHudCache.povHidesVanilla()) {
               HudRegistryScan.extractAttachedOnly(HudRegistryScan.SCOREBOARD, graphics, delta);
            } else {
               original.call(self, graphics, delta);
            }
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
            }
         }
      } else if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         boolean content = RetainedHudCache.willBlitLayer(RetainedHudCache.LAYER_STATIC_PACKETS);
         RetainedHudCache.stratumIf(graphics, content);
         if (content) {
            RetainedHudCache.blitLayer(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
         }
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractEffects(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$hotbarEffects(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_HOTBAR_BARS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_HOTBAR_BARS || pass) {
         if (!io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_EFFECTS)) {
            return;
         }
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
         }
         try {
            if (RetainedHudCache.povHidesVanilla()) {
               HudRegistryScan.extractAttachedOnly(HudRegistryScan.MOB_EFFECTS, graphics, delta);
            } else {
               original.call(self, graphics, delta);
            }
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
            }
         }
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractBossOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$hotbarBossBar(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_HOTBAR_BARS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_HOTBAR_BARS || pass) {
         if (!io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_BOSS)) {
            return;
         }
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
         }
         try {
            if (RetainedHudCache.povHidesVanilla()) {
               HudRegistryScan.extractAttachedOnly(HudRegistryScan.BOSS_BAR, graphics, delta);
            } else {
               original.call(self, graphics, delta);
            }
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_HOTBAR_BARS, graphics);
            }
         }
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractDemoOverlay(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticDemo(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_STATIC_PACKETS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS || pass) {
         if (!io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_SCOREBOARD)) {
            return;
         }
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
         }
         try {
            if (RetainedHudCache.povHidesVanilla()) {
               HudRegistryScan.extractAttachedOnly(HudRegistryScan.DEMO_TIMER, graphics, delta);
            } else {
               original.call(self, graphics, delta);
            }
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
            }
         }
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractOverlayMessage(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticOverlayMessage(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_STATIC_PACKETS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS || pass) {
         if (!io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_ACTIONBAR)) {
            return;
         }
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
         }
         try {
            // Visibility "Hide Action Bar" hides the vanilla element only (other mods' action-bar elements still draw); it is
            // part of the static layer key (Visibility.hidesActionBar in HudKeys). Readers of the action
            // bar text (secrets, mana) are unaffected: only the draw is skipped.
            if (RetainedHudCache.povHidesVanilla() || com.engineerclient.render.Visibility.hidesActionBar()) {
               HudRegistryScan.extractAttachedOnly(HudRegistryScan.OVERLAY_MESSAGE, graphics, delta);
            } else {
               original.call(self, graphics, delta);
            }
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
            }
         }
      }
   }

   // titles stay visible while POV Previews covers the screen (mods' alerts use them): no hide routing here
   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractTitle(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticTitle(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_STATIC_PACKETS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS || pass) {
         if (!io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_TITLE)) {
            return;
         }
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
         }
         try {
            original.call(self, graphics, delta);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
            }
         }
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractChat(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$staticChat(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      boolean pass = RetainedHudCache.passLive(RetainedHudCache.LAYER_STATIC_PACKETS);
      if (!RetainedHudCache.isActiveThisFrame() || RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_STATIC_PACKETS || pass) {
         if (!io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_CHAT)) {
            return;
         }
         if (pass) {
            RetainedHudCache.beginPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
         }
         try {
            if (RetainedHudCache.povHidesVanilla()) {
               HudRegistryScan.extractAttachedOnly(HudRegistryScan.CHAT, graphics, delta);
            } else {
               original.call(self, graphics, delta);
            }
         } finally {
            io.github.aeterna.gui.HudUnitRegions.exit();
            if (pass) {
               RetainedHudCache.endPass(RetainedHudCache.LAYER_STATIC_PACKETS, graphics);
            }
         }
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractTabList(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V")
   )
   private void aeterna$liveTabList(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (RetainedHudCache.capturingLayer() == RetainedHudCache.LAYER_NONE) {
         if (RetainedHudCache.povHidesVanilla()) {
            HudRegistryScan.extractAttachedOnly(HudRegistryScan.PLAYER_LIST, graphics, delta);
            return;
         }
         // vanilla extractTabList opens its own stratum right before drawing the visible tab list; this extra one was
         // always empty (kept behind the A/B toggle)
         if (RetainedHudCache.isActiveThisFrame() && !HudWaveStats.zeroAllocFrame) {
            graphics.nextStratum();
         }
         original.call(self, graphics, delta);
      }
   }

   // Inside vanilla extractTabList, after its live setVisible(...) decision and nextStratum: draw the retained tab layer
   // (captured right away when its version/inputs changed or on the first visible frame) instead of re-extracting the
   // whole list every frame. 26.3 call verified with javap: PlayerTabOverlay.extractRenderState(GuiGraphicsExtractor, int,
   // Scoreboard, Objective) in Hud.extractTabList.
   @Redirect(
      method = "extractTabList",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/gui/components/PlayerTabOverlay;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;ILnet/minecraft/world/scores/Scoreboard;Lnet/minecraft/world/scores/Objective;)V"
      )
   )
   private void aeterna$retainedTabList(PlayerTabOverlay tab, GuiGraphicsExtractor graphics, int screenWidth, Scoreboard scoreboard, Objective objective) {
      RetainedHudCache.extractTabList(tab, graphics, screenWidth, scoreboard, objective);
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
   // ---- Q17 unit boundaries inside Hud.extractHotbarAndDecorations (HudUnitRegions): outside a vanilla layer capture these
   // only call through. Partial captures skip the units they do not redraw.
   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractItemHotbar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$unitHotbar(Hud self, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_HOTBAR)) {
         try {
            original.call(self, graphics, delta);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/spectator/SpectatorGui;extractHotbar(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
   private void aeterna$unitSpectatorHotbar(net.minecraft.client.gui.components.spectator.SpectatorGui gui, GuiGraphicsExtractor graphics, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_HOTBAR)) {
         try {
            original.call(gui, graphics);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractPlayerHealth(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
   private void aeterna$unitStatus(Hud self, GuiGraphicsExtractor graphics, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_STATUS)) {
         try {
            original.call(self, graphics);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   // vanilla's contextual bar block runs inline after extractVehicleHealth: its calls are wrapped below
   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractVehicleHealth(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
   private void aeterna$unitVehicle(Hud self, GuiGraphicsExtractor graphics, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_VEHICLE)) {
         try {
            original.call(self, graphics);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/contextualbar/ContextualBar;extractBackground(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$unitContextBackground(net.minecraft.client.gui.contextualbar.ContextualBar bar, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_CONTEXT)) {
         try {
            original.call(bar, graphics, delta);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/contextualbar/ContextualBar;extractExperienceLevel(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/gui/Font;I)V"))
   private void aeterna$unitContextLevel(GuiGraphicsExtractor graphics, net.minecraft.client.gui.Font font, int level, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_CONTEXT)) {
         try {
            original.call(graphics, font, level);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/contextualbar/ContextualBar;extractRenderState(Lnet/minecraft/client/gui/GuiGraphicsExtractor;Lnet/minecraft/client/DeltaTracker;)V"))
   private void aeterna$unitContextBar(net.minecraft.client.gui.contextualbar.ContextualBar bar, GuiGraphicsExtractor graphics, DeltaTracker delta, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_CONTEXT)) {
         try {
            original.call(bar, graphics, delta);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/Hud;extractSelectedItemName(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
   private void aeterna$unitItemName(Hud self, GuiGraphicsExtractor graphics, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_ITEM_NAME)) {
         try {
            original.call(self, graphics);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }

   @WrapOperation(method = "extractHotbarAndDecorations", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/spectator/SpectatorGui;extractAction(Lnet/minecraft/client/gui/GuiGraphicsExtractor;)V"))
   private void aeterna$unitSpectatorAction(net.minecraft.client.gui.components.spectator.SpectatorGui gui, GuiGraphicsExtractor graphics, Operation<Void> original) {
      if (io.github.aeterna.gui.HudUnitRegions.enter(io.github.aeterna.gui.HudUnits.U_ITEM_NAME)) {
         try {
            original.call(gui, graphics);
         } finally {
            io.github.aeterna.gui.HudUnitRegions.setUnit(io.github.aeterna.gui.HudUnits.U_HOTBAR);
         }
      }
   }
}
