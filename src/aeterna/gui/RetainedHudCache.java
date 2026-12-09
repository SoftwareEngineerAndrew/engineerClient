package io.github.aeterna.gui;

import com.adm.features.impl.skyblock.PlayerDisplay;
import com.engineerclient.hud.HudEditor;
import com.engineerclient.misc.ScoreboardLines;
import com.engineerclient.render.ScoreboardNametags;
import com.engineerclient.render.Visibility;
import com.mojang.blaze3d.pipeline.RenderTarget;
import com.mojang.blaze3d.pipeline.TextureTarget;
import com.mojang.blaze3d.platform.Window;
import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.GpuFormat;
import com.mojang.renderpearl.api.textures.FilterMode;
import com.mojang.renderpearl.api.textures.GpuSampler;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FrameWatch;
import io.github.aeterna.ModCompat;
import io.github.aeterna.RenderStateCache;
import io.github.aeterna.StateVerifier;
import io.github.aeterna.mixin.BossHealthOverlayAccessor;
import io.github.aeterna.mixin.ChatComponentAccessor;
import io.github.aeterna.mixin.GameRendererHudAccessor;
import io.github.aeterna.mixin.HudStateAccessor;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.client.gui.render.GuiRenderer;
import net.minecraft.client.gui.render.TextureSetup;
import net.minecraft.client.gui.render.pip.GuiBannerResultRenderer;
import net.minecraft.client.gui.render.pip.GuiBookModelRenderer;
import net.minecraft.client.gui.render.pip.GuiEntityRenderer;
import net.minecraft.client.gui.render.pip.GuiProfilerChartRenderer;
import net.minecraft.client.gui.render.pip.GuiSkinRenderer;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.renderer.state.gui.BlitRenderState;
import net.minecraft.client.renderer.state.gui.GuiRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.ItemCooldowns;
import org.joml.Matrix3x2f;
import org.joml.Vector4f;
import org.jspecify.annotations.Nullable;

// 4 offscreen TextureTarget layers, each redrawn only on own state change: HOTBAR_BARS (hotbar, item name, hp/armor/food/air/xp;
// instant), THIRD_PARTY_MOD_HUDS (20fps cap on client ticks), ENGINEER_HUDS (EngineerHudCache events; Dungeon Map markers
// live separately), STATIC_PACKETS (scoreboard, bossbar, effects, actionbar, titles, chat; on packet). Crosshair, camera
// overlays, tab list, subtitles, hands: live every frame.
public final class RetainedHudCache {
   public static final int LAYER_NONE = -1;
   public static final int LAYER_HOTBAR_BARS = 0;
   public static final int LAYER_THIRD_PARTY_MOD_HUDS = 1;
   public static final int LAYER_ENGINEER_HUDS = 2;
   public static final int LAYER_STATIC_PACKETS = 3;
   public static final int LAYER_COUNT = 4;

   // GUI ring slots: per frame up to 1 layer capture + 1 composite (capture GuiRenderer) + 1 main GuiRenderer render,
   // each rotating the shared DynamicTransforms ring, x frames in flight
   public static final int RING_BUFFER_SLOTS = 16;

   private static final Vector4f CLEAR_ZERO = new Vector4f(0.0F, 0.0F, 0.0F, 0.0F);
   private static final Matrix3x2f IDENTITY_POSE = new Matrix3x2f();

   private static final HudLayerTarget[] LAYERS = {
      new HudLayerTarget("aeterna:hud_hotbar_bars"),
      new HudLayerTarget("aeterna:hud_third_party_mods"),
      new HudLayerTarget("aeterna:hud_engineer_huds"),
      new HudLayerTarget("aeterna:hud_static_packets")
   };
   private static final HudLayerTarget ENGINEER_STATIC_LAYER = new HudLayerTarget("aeterna:hud_engineer_static");
   private static final HudLayerTarget ENGINEER_SLOW_LAYER = new HudLayerTarget("aeterna:hud_engineer_slow");
   // Tab list: its own retained target drawn live above the composite (never merged into it), captured immediately when
   // its fingerprint changes or it becomes visible (not through the 1-layer/frame scheduler: a stale tab is a wrong frame).
   private static final HudLayerTarget TAB_LAYER = new HudLayerTarget("aeterna:hud_tab_list");
   // Single pre-composited HUD target (all layers merged in z-order); rebuilt only when any layer changes.
   // Cuts steady-state HUD compositing down to 1 blit when >= 3 layers are active.
   private static final HudLayerTarget COMPOSITE_LAYER = new HudLayerTarget("aeterna:hud_composite");
   // z-order of the 6 rebuildable layers (scheduler tie-break order)
   private static final HudLayerTarget[] SCHEDULE_ORDER = {
      LAYERS[LAYER_HOTBAR_BARS], LAYERS[LAYER_THIRD_PARTY_MOD_HUDS], ENGINEER_STATIC_LAYER, ENGINEER_SLOW_LAYER, LAYERS[LAYER_ENGINEER_HUDS], LAYERS[LAYER_STATIC_PACKETS]
   };
   private static final boolean[] SCHEDULE_DIRTY = new boolean[SCHEDULE_ORDER.length];
   // when each layer first went dirty without being rebuilt (0 = clean)
   private static final long[] SCHEDULE_SINCE = new long[SCHEDULE_ORDER.length];
   private static final int[] SCHEDULE_MASKS = {
      FrameWatch.HUD_MASK_HOTBAR, FrameWatch.HUD_MASK_MODS, FrameWatch.HUD_MASK_ENG_STATIC, FrameWatch.HUD_MASK_ENG_SLOW, FrameWatch.HUD_MASK_ENG_DYN, FrameWatch.HUD_MASK_STATIC
   };

   // Captures and the composite are extracted into this state and drawn by their own GuiRenderer. The game's GUI state
   // is never flushed mid-frame, so nothing queued live (tints, POV feeds, blur markers) can be baked into a layer or
   // dropped from the live frame on rebuild frames: a frame with a capture looks exactly like one without.
   private static final GuiRenderState CAPTURE_STATE = new GuiRenderState();
   private static @Nullable GuiRenderer captureRenderer;
   // Diagnostics: frames whose capture found live elements already queued (would have leaked under the old shared state).
   public static long liveElementsAtCapture;

   private static int capturingLayer = LAYER_NONE;
   private static boolean flushing;
   private static boolean activeThisFrame;
   private static boolean compositeActiveThisFrame;

   private static int cachedWidth = -1;
   private static int cachedHeight = -1;
   private static int cachedGuiScale = -1;
   private static int cachedEpoch = -1;
   private static @Nullable ClientLevel cachedLevel;
   private static long hudFrameStartNs;
   private static int lastHotbarFpTick = Integer.MIN_VALUE;
   private static long lastHotbarFp;
   private static int lastStaticFpTick = Integer.MIN_VALUE;
   private static long lastStaticFp;

   public static int clampOverlayMessageTime(int t) {
      return t <= 20 ? t : 21;
   }

   public static int clampToolHighlightTimer(int t) {
      return t <= 10 ? t : 11;
   }

   public static int clampTitleTime(int time, int fadeIn, int stay, int fadeOut) {
      if (time <= 0) {
         return 0;
      }
      if (time > fadeOut && time <= stay + fadeOut) {
         return fadeOut + 1;
      }
      return time;
   }

   private static final class HudLayerTarget {
      final String name;
      @Nullable TextureTarget target;
      boolean hasContent;
      boolean hasDrawnContent;
      long lastFingerprint;
      int lastTick = Integer.MIN_VALUE;
      long lastRebuildNs;
      long rebuildCount;
      long reuseCount;
      boolean hasTightBounds;
      int bx0;
      int by0;
      int bx1;
      int by1;
      // Scheduler wait stats for the profiler.
      long waitNsTotal;
      long waitNsMax;
      long waitedRebuilds;
      long starvedFrames;
      // Cached blit element (immutable record): rebuilt only when the target view, tight bounds or GUI size change.
      @Nullable BlitRenderState blitState;
      @Nullable GpuTextureView blitView;
      int blitGuiW = -1;
      int blitGuiH = -1;
      int blitX0;
      int blitY0;
      int blitX1;
      int blitY1;
      boolean blitTight;
      boolean blitEmpty;

      HudLayerTarget(String name) {
         this.name = name;
      }

      long tightArea() {
         return this.hasTightBounds ? (long)(this.bx1 - this.bx0) * (this.by1 - this.by0) : Long.MAX_VALUE;
      }

      void invalidate() {
         this.hasContent = false;
      }

      void destroyTarget() {
         if (this.target != null) {
            this.target.destroyBuffers();
            this.target = null;
         }
         this.hasContent = false;
         this.hasDrawnContent = false;
         this.blitState = null;
         this.blitView = null;
      }
   }

   // POV Previews (Mod HUDs) covering the screen this frame: vanilla HUD elements (except titles/subtitles) are routed to
   // "attached elements only" in HudRetainedCacheMixin, and the flag is part of the hotbar/static/engineer fingerprints so a
   // layer captured while hidden is never reused once covering ends (and vice versa).
   private static boolean povHide;
   private static boolean lastPovHide;

   public static boolean povHidesVanilla() {
      return povHide;
   }

   private static void updatePovHide() {
      boolean hide;
      try {
         hide = com.engineerclient.pov.PosePov.hidesVanillaHud();
      } catch (Throwable t) {
         hide = false;
      }
      povHide = hide;
      if (hide) {
         // hide routing reads the registry scan; keep it resolved even while the retained cache is bypassed
         HudRegistryScan.refresh();
      }
      if (hide != lastPovHide) {
         lastPovHide = hide;
         HudWaveStats.inc(HudWaveStats.POV_HIDE_TRANSITIONS);
      }
      if (hide) {
         HudWaveStats.inc(HudWaveStats.POV_HIDDEN_FRAMES);
      }
   }

   private RetainedHudCache() {
   }

   public static int capturingLayer() {
      return capturingLayer;
   }

   public static boolean isFlushing() {
      return flushing;
   }

   public static boolean isActiveThisFrame() {
      return activeThisFrame;
   }

   public static long totalRebuilds() {
      long sum = ENGINEER_STATIC_LAYER.rebuildCount + ENGINEER_SLOW_LAYER.rebuildCount;
      for (int i = 0; i < LAYER_COUNT; i++) {
         sum += LAYERS[i].rebuildCount;
      }
      return sum;
   }

   public static long totalReuses() {
      long sum = ENGINEER_STATIC_LAYER.reuseCount + ENGINEER_SLOW_LAYER.reuseCount + COMPOSITE_LAYER.reuseCount;
      for (int i = 0; i < LAYER_COUNT; i++) {
         sum += LAYERS[i].reuseCount;
      }
      return sum;
   }

   // Per-layer dirty->rebuilt latency and frames spent waiting behind another layer; profiler resets at session start.
   public static String schedulerJson() {
      StringBuilder sb = new StringBuilder(512).append('{');
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         HudLayerTarget t = SCHEDULE_ORDER[i];
         if (i > 0) {
            sb.append(", ");
         }
         sb.append(String.format(
            java.util.Locale.ROOT,
            "\"%s\": {\"rebuilds\": %d, \"avgWaitMs\": %.3f, \"maxWaitMs\": %.3f, \"starvedFrames\": %d}",
            t.name.substring(t.name.indexOf(':') + 1),
            t.waitedRebuilds,
            t.waitedRebuilds == 0L ? 0.0 : t.waitNsTotal / 1_000_000.0 / t.waitedRebuilds,
            t.waitNsMax / 1_000_000.0,
            t.starvedFrames
         ));
      }
      return sb.append(", \"liveElementsAtCapture\": ").append(liveElementsAtCapture).append('}').toString();
   }

   public static void resetSchedulerStats() {
      for (HudLayerTarget t : SCHEDULE_ORDER) {
         t.waitNsTotal = 0L;
         t.waitNsMax = 0L;
         t.waitedRebuilds = 0L;
         t.starvedFrames = 0L;
      }
      liveElementsAtCapture = 0L;
   }

   public static void invalidateLayer(int layerId) {
      if (layerId >= 0 && layerId < LAYER_COUNT) {
         LAYERS[layerId].invalidate();
         if (layerId == LAYER_ENGINEER_HUDS) {
            ENGINEER_STATIC_LAYER.invalidate();
            ENGINEER_SLOW_LAYER.invalidate();
         }
         COMPOSITE_LAYER.invalidate();
      }
   }

   public static void invalidateAll() {
      for (int i = 0; i < LAYER_COUNT; i++) {
         LAYERS[i].invalidate();
      }
      ENGINEER_STATIC_LAYER.invalidate();
      ENGINEER_SLOW_LAYER.invalidate();
      COMPOSITE_LAYER.invalidate();
      TAB_LAYER.invalidate();
      com.engineerclient.hud.EngineerHudCache.clearLiveMapPlayers();
   }

   public static void destroy() {
      for (int i = 0; i < LAYER_COUNT; i++) {
         LAYERS[i].destroyTarget();
      }
      ENGINEER_STATIC_LAYER.destroyTarget();
      ENGINEER_SLOW_LAYER.destroyTarget();
      COMPOSITE_LAYER.destroyTarget();
      TAB_LAYER.destroyTarget();
      CAPTURE_STATE.reset();
      if (captureRenderer != null) {
         captureRenderer.close();
         captureRenderer = null;
      }
      com.engineerclient.hud.EngineerHudCache.clearLiveMapPlayers();
      cachedWidth = -1;
      cachedHeight = -1;
      cachedGuiScale = -1;
      cachedEpoch = -1;
      cachedLevel = null;
      activeThisFrame = false;
      lastHotbarFpTick = Integer.MIN_VALUE;
      lastStaticFpTick = Integer.MIN_VALUE;
   }

   public static boolean shouldSkipDuringCapture(int activeCaptureLayer, int elementLayer) {
      return activeCaptureLayer != LAYER_NONE && activeCaptureLayer != elementLayer;
   }

   public static boolean shouldRenderEngineerInFabricSlot() {
      return !activeThisFrame;
   }

   // Oldest dirty layer wins (ties: lowest index = z-order). Updates since[]: stamps newly dirty layers with nowNs,
   // clears clean ones. Pinned by RetainedArchitectureTest (no layer can starve behind one that is dirty every frame).
   public static int pickLayerToRebuild(boolean[] dirty, long[] since, long nowNs) {
      int pick = -1;
      for (int i = 0; i < dirty.length; i++) {
         if (!dirty[i]) {
            since[i] = 0L;
            continue;
         }
         if (since[i] == 0L) {
            since[i] = nowNs;
         }
         if (pick < 0 || since[i] < since[pick]) {
            pick = i;
         }
      }
      return pick;
   }

   public static boolean shouldRebuildThirdPartyModHuds(boolean hasContent, int hudTick, int lastTick, boolean sleeping) {
      return !hasContent || sleeping || hudTick != lastTick;
   }

   // Live frame counter (tab list "first visible frame" detection).
   private static long frameCounter;

   // called @HEAD Hud.extractRenderState (live pass); layer captures run on CAPTURE_STATE, never the live GUI state
   public static void beginMainHudFrame(Hud hud, GuiGraphicsExtractor mainGraphics, DeltaTracker delta) {
      Minecraft mc = Minecraft.getInstance();
      frameCounter++;
      // hide routing applies in bypass mode too (wraps call vanilla directly there)
      updatePovHide();
      if (shouldBypass(mc, hud)) {
         // Keep offscreen TextureTargets alive across brief bypasses (warps, loading screens, F1/F3)
         // so returning to gameplay doesn't re-allocate 6 Vulkan framebuffers in one frame.
         // Only destroy targets when Aeterna itself is disabled.
         if (!Aeterna.enabled) {
            if (cachedWidth != -1) {
               destroy();
            }
         } else {
            invalidateAll();
         }
         activeThisFrame = false;
         compositeActiveThisFrame = false;
         crosshairBakedThisFrame = false;
         cameraFastPathThisFrame = false;
         // no rebuild can run while bypassed (loading screens, F1): waiting time starts when the cache resumes
         java.util.Arrays.fill(SCHEDULE_SINCE, 0L);
         return;
      }

      Window window = mc.getWindow();
      int width = window.getWidth();
      int height = window.getHeight();
      int guiScale = window.getGuiScale();
      if (width <= 0 || height <= 0) {
         activeThisFrame = false;
         crosshairBakedThisFrame = false;
         cameraFastPathThisFrame = false;
         return;
      }

      int epoch = RenderStateCache.currentEpoch();
      ClientLevel level = mc.level;
      if (width != cachedWidth || height != cachedHeight) {
         for (int i = 0; i < LAYER_COUNT; i++) {
            LAYERS[i].destroyTarget();
         }
         ENGINEER_STATIC_LAYER.destroyTarget();
         ENGINEER_SLOW_LAYER.destroyTarget();
         COMPOSITE_LAYER.destroyTarget();
         TAB_LAYER.destroyTarget();
         cachedWidth = width;
         cachedHeight = height;
         cachedGuiScale = guiScale;
         cachedEpoch = epoch;
         cachedLevel = level;
      } else if (guiScale != cachedGuiScale || epoch != cachedEpoch || level != cachedLevel) {
         invalidateAll();
         cachedGuiScale = guiScale;
         cachedEpoch = epoch;
         cachedLevel = level;
      }

      activeThisFrame = true;
      hudFrameStartNs = (FrameWatch.running() || io.github.aeterna.prof.AeternaProfiler.active) ? System.nanoTime() : 0L;
      HudStateAccessor hudAcc = (HudStateAccessor)hud;
      int hudTick = hudAcc.aeterna$tickCount();
      LocalPlayer player = mc.player;
      long nowNs = System.nanoTime();

      if (hudTick != lastPlanTick) {
         lastPlanTick = hudTick;
         HudRegistryScan.refresh();
         planCameraOverlays(mc, player);
      }
      cameraFastPathThisFrame = cameraFastPathPlanned;

      long hotbarFp;
      boolean hotbarPovChanged = povHide != hotbarFpPovHide;
      if (!LAYERS[LAYER_HOTBAR_BARS].hasContent || hudTick != lastHotbarFpTick || hotbarPovChanged) {
         hotbarFp = computeHotbarBarsFingerprint(mc, player, hudAcc, hudTick);
         lastHotbarFp = hotbarFp;
         lastHotbarFpTick = hudTick;
         hotbarFpPovHide = povHide;
      } else {
         hotbarFp = lastHotbarFp;
      }
      boolean hotbarDirty = !LAYERS[LAYER_HOTBAR_BARS].hasContent || hotbarFp != LAYERS[LAYER_HOTBAR_BARS].lastFingerprint;

      long staticFp;
      if (!LAYERS[LAYER_STATIC_PACKETS].hasContent || hudTick != lastStaticFpTick || povHide != staticFpPovHide) {
         staticFp = computeStaticPacketsFingerprint(mc, player, hud, hudAcc, hudTick);
         lastStaticFp = staticFp;
         lastStaticFpTick = hudTick;
         staticFpPovHide = povHide;
      } else {
         staticFp = lastStaticFp;
      }
      boolean staticDirty = !LAYERS[LAYER_STATIC_PACKETS].hasContent || staticFp != LAYERS[LAYER_STATIC_PACKETS].lastFingerprint;

      boolean sleeping = player.getSleepTimer() > 0;
      boolean thirdPartyDirty;
      if (thirdPartyIdle(sleeping)) {
         // Nothing can draw in the third-party slot: no non-vanilla element attached under SLEEP (derived from Fabric's
         // registry) and no vanilla sleep fade. Keep the layer as "captured, empty" instead of re-capturing every tick.
         thirdPartyDirty = false;
         HudLayerTarget tp = LAYERS[LAYER_THIRD_PARTY_MOD_HUDS];
         if (!tp.hasContent || tp.hasDrawnContent) {
            tp.hasContent = true;
            tp.hasDrawnContent = false;
            tp.hasTightBounds = false;
            tp.lastTick = hudTick;
            COMPOSITE_LAYER.invalidate();
         }
         HudWaveStats.inc(HudWaveStats.THIRD_PARTY_SKIPS);
      } else {
         thirdPartyDirty = shouldRebuildThirdPartyModHuds(
            LAYERS[LAYER_THIRD_PARTY_MOD_HUDS].hasContent,
            hudTick,
            LAYERS[LAYER_THIRD_PARTY_MOD_HUDS].lastTick,
            sleeping
         );
      }

      long engineerFp = com.engineerclient.hud.EngineerHudCache.computeFingerprint(hudTick, nowNs);
      long engineerStaticFp = com.engineerclient.hud.EngineerHudCache.lastStaticFp();
      long engineerSlowFp = com.engineerclient.hud.EngineerHudCache.lastSlowFp();
      boolean engineerStaticDirty = !ENGINEER_STATIC_LAYER.hasContent || engineerStaticFp != ENGINEER_STATIC_LAYER.lastFingerprint;
      boolean engineerSlowDirty = !ENGINEER_SLOW_LAYER.hasContent || engineerSlowFp != ENGINEER_SLOW_LAYER.lastFingerprint;
      boolean engineerDirty = !LAYERS[LAYER_ENGINEER_HUDS].hasContent || engineerFp != LAYERS[LAYER_ENGINEER_HUDS].lastFingerprint;

      // Rebuild at most 1 layer per frame (staggers full-HUD rebuilds after warps). The dirty layer that has waited
      // longest goes first, so a layer that is dirty every frame (coords/direction HUDs while moving) can never
      // starve chat/scoreboard; ties keep the z-order (hotbar first).
      HudLayerTarget[] order = SCHEDULE_ORDER;
      boolean[] dirty = SCHEDULE_DIRTY;
      dirty[0] = hotbarDirty;
      dirty[1] = thirdPartyDirty;
      dirty[2] = engineerStaticDirty;
      dirty[3] = engineerSlowDirty;
      dirty[4] = engineerDirty;
      dirty[5] = staticDirty;
      long[] since = SCHEDULE_SINCE;
      int pick = pickLayerToRebuild(dirty, since, nowNs);
      for (int i = 0; i < order.length; i++) {
         if (dirty[i] && i != pick) {
            order[i].starvedFrames++;
         }
      }

      boolean anyRebuilt = false;
      if (pick >= 0) {
         HudLayerTarget layer = order[pick];
         long dirtySince = since[pick];
         boolean firstBuild = !layer.hasContent;
         boolean ok = switch (pick) {
            case 0 -> captureLayer(LAYER_HOTBAR_BARS, hud, delta, mc, width, height);
            case 1 -> captureLayer(LAYER_THIRD_PARTY_MOD_HUDS, hud, delta, mc, width, height);
            case 2 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_STATIC, delta, mc, width, height);
            case 3 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_SLOW, delta, mc, width, height);
            case 4 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_FAST, delta, mc, width, height);
            default -> captureLayer(LAYER_STATIC_PACKETS, hud, delta, mc, width, height);
         };
         if (ok) {
            layer.lastFingerprint = switch (pick) {
               case 0 -> hotbarFp;
               case 1 -> layer.lastFingerprint;
               case 2 -> engineerStaticFp;
               case 3 -> engineerSlowFp;
               case 4 -> engineerFp;
               default -> staticFp;
            };
            layer.lastTick = hudTick;
            layer.lastRebuildNs = nowNs;
            long waited = nowNs - dirtySince;
            layer.waitNsTotal += waited;
            layer.waitedRebuilds++;
            if (waited > layer.waitNsMax) {
               layer.waitNsMax = waited;
            }
            since[pick] = 0L;
            anyRebuilt = true;
            HudWaveStats.inc(REBUILD_COUNTERS[pick]);
            if (pick == 0) {
               hotbarCapturedCrosshairTerm = currentCrosshairTerm;
               if (firstBuild) {
                  HudWaveStats.hotbarFirstBuilds++;
               }
               HudWaveStats.attributeTerms(HOTBAR_TERMS, HOTBAR_TERMS_AT_CAPTURE, HudWaveStats.HOTBAR_TERM_CHANGES, firstBuild);
            } else if (pick == 5) {
               if (firstBuild) {
                  HudWaveStats.staticFirstBuilds++;
               }
               HudWaveStats.attributeTerms(STATIC_TERMS, STATIC_TERMS_AT_CAPTURE, HudWaveStats.STATIC_TERM_CHANGES, firstBuild);
            }
            if (layer.hasDrawnContent) {
               int mask = SCHEDULE_MASKS[pick];
               FrameWatch.recordHudRebuild(mask);
               io.github.aeterna.prof.AeternaProfiler.recordHudRebuild(mask);
            }
         }
      }

      if (activeThisFrame) {
         boolean overlayActive = com.engineerclient.hud.EngineerHudCache.hasActiveOverlay();
         boolean preferDirectTight = shouldPreferDirectTightBlits(width, height, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight(), overlayActive);
         if (!preferDirectTight && (anyRebuilt || !COMPOSITE_LAYER.hasContent)) {
            rebuildComposite(mc, width, height);
            HudWaveStats.inc(HudWaveStats.REBUILD_COMPOSITE);
         }
         compositeActiveThisFrame = !preferDirectTight
            && COMPOSITE_LAYER.hasContent
            && COMPOSITE_LAYER.hasDrawnContent
            && !overlayActive;
         // live crosshair skipped only while the blitted hotbar layer was captured with the same crosshair state
         crosshairBakedThisFrame = currentCrosshairTerm != 0
            && hotbarCapturedCrosshairTerm == currentCrosshairTerm
            && LAYERS[LAYER_HOTBAR_BARS].hasContent;
      } else {
         compositeActiveThisFrame = false;
         crosshairBakedThisFrame = false;
         cameraFastPathThisFrame = false;
      }
   }

   private static final int[] REBUILD_COUNTERS = {
      HudWaveStats.REBUILD_HOTBAR, HudWaveStats.REBUILD_THIRD_PARTY, HudWaveStats.REBUILD_ENG_STATIC, HudWaveStats.REBUILD_ENG_SLOW,
      HudWaveStats.REBUILD_ENG_FAST, HudWaveStats.REBUILD_STATIC
   };

   private static int lastPlanTick = Integer.MIN_VALUE;
   private static boolean hotbarFpPovHide;
   private static boolean staticFpPovHide;

   // Third-party layer has nothing to capture: derived from Fabric's registry (no non-vanilla element under SLEEP besides
   // our own Engineer HUD element) and the vanilla sleep fade being off.
   public static boolean thirdPartyIdle(boolean sleeping) {
      return HudWaveStats.skipIdleThirdParty
         && !sleeping
         && !HudRegistryScan.unavailable()
         && HudRegistryScan.attached(HudRegistryScan.SLEEP) == 0;
   }

   // Bypass composite only when <= Tunables.hudDirectBlitMaxLayers (2) active layers exist; with more, 1 composite blit
   // avoids 4-6 separate swapchain texture/pipeline binds per frame.
   private static boolean shouldPreferDirectTightBlits(int fbW, int fbH, int guiW, int guiH, boolean overlayActive) {
      if (guiW <= 0 || guiH <= 0 || overlayActive) {
         return false;
      }
      int activeLayers = 0;

      for (int i = 0; i <= LAYER_STATIC_PACKETS + 2; i++) {
         HudLayerTarget t = (i < LAYER_COUNT) ? LAYERS[i] : (i == LAYER_COUNT ? ENGINEER_STATIC_LAYER : ENGINEER_SLOW_LAYER);
         if (!t.hasContent || !t.hasDrawnContent) {
            continue;
         }
         activeLayers++;
         if (activeLayers > io.github.aeterna.Tunables.hudDirectBlitMaxLayers) {
            return false;
         }
      }
      return activeLayers >= 1;
   }

   private static void rebuildComposite(Minecraft mc, int width, int height) {
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc);
      try {
         boolean any = false;
         any |= queueCompositeBlit(LAYERS[LAYER_HOTBAR_BARS], graphics, any);
         any |= queueCompositeBlit(LAYERS[LAYER_THIRD_PARTY_MOD_HUDS], graphics, any);
         any |= queueCompositeBlit(ENGINEER_STATIC_LAYER, graphics, any);
         any |= queueCompositeBlit(ENGINEER_SLOW_LAYER, graphics, any);
         any |= queueCompositeBlit(LAYERS[LAYER_ENGINEER_HUDS], graphics, any);
         any |= queueCompositeBlit(LAYERS[LAYER_STATIC_PACKETS], graphics, any);
         if (!any) {
            CAPTURE_STATE.reset();
            COMPOSITE_LAYER.hasContent = true;
            COMPOSITE_LAYER.hasDrawnContent = false;
            return;
         }
         flushCapturedLayer(COMPOSITE_LAYER, graphics, gr, width, height);
      } catch (Throwable t) {
         CAPTURE_STATE.reset();
         COMPOSITE_LAYER.hasContent = false;
         COMPOSITE_LAYER.hasDrawnContent = false;
      } finally {
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   private static boolean queueCompositeBlit(HudLayerTarget src, GuiGraphicsExtractor graphics, boolean needStratum) {
      TextureTarget target = src.target;
      if (target == null || !src.hasContent || !src.hasDrawnContent) {
         return false;
      }
      GpuTextureView colorView = target.getColorTextureView();
      if (colorView == null) {
         return false;
      }
      if (needStratum) {
         graphics.nextStratum();
      }
      enqueueBlit(src, graphics);
      return true;
   }

   private static void enqueueBlit(HudLayerTarget layer, GuiGraphicsExtractor graphics) {
      TextureTarget target = layer.target;
      if (target == null) {
         return;
      }
      GpuTextureView colorView = target.getColorTextureView();
      if (colorView == null) {
         return;
      }
      int guiW = graphics.guiWidth();
      int guiH = graphics.guiHeight();
      boolean tight = layer.hasTightBounds && guiW > 0 && guiH > 0;
      if (HudWaveStats.zeroAllocFrame
         && layer.blitView == colorView
         && layer.blitGuiW == guiW
         && layer.blitGuiH == guiH
         && layer.blitTight == tight
         && (!tight || layer.blitX0 == layer.bx0 && layer.blitY0 == layer.by0 && layer.blitX1 == layer.bx1 && layer.blitY1 == layer.by1)) {
         if (!layer.blitEmpty && layer.blitState != null) {
            graphics.guiRenderState.addGuiElement(layer.blitState);
            HudWaveStats.inc(HudWaveStats.BLIT_STATE_REUSES);
         }
         return;
      }
      int x0 = 0;
      int y0 = 0;
      int x1 = guiW;
      int y1 = guiH;
      float u0 = 0.0F;
      float u1 = 1.0F;
      float v0 = 1.0F;
      float v1 = 0.0F;
      layer.blitView = colorView;
      layer.blitGuiW = guiW;
      layer.blitGuiH = guiH;
      layer.blitTight = tight;
      layer.blitX0 = layer.bx0;
      layer.blitY0 = layer.by0;
      layer.blitX1 = layer.bx1;
      layer.blitY1 = layer.by1;
      layer.blitEmpty = false;
      layer.blitState = null;
      if (tight) {
         x0 = Math.max(0, Math.min(guiW, layer.bx0));
         y0 = Math.max(0, Math.min(guiH, layer.by0));
         x1 = Math.max(0, Math.min(guiW, layer.bx1));
         y1 = Math.max(0, Math.min(guiH, layer.by1));
         if (x0 >= x1 || y0 >= y1) {
            layer.blitEmpty = true;
            return;
         }
         u0 = (float)x0 / (float)guiW;
         u1 = (float)x1 / (float)guiW;
         v0 = 1.0F - (float)y0 / (float)guiH;
         v1 = 1.0F - (float)y1 / (float)guiH;
      }
      GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
      HudWaveStats.inc(HudWaveStats.BLIT_STATE_REBUILDS);
      BlitRenderState state;
      graphics.guiRenderState.addGuiElement(
         state = new BlitRenderState(
            RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA,
            TextureSetup.singleTexture(colorView, sampler),
            IDENTITY_POSE,
            x0,
            y0,
            x1,
            y1,
            u0,
            u1,
            v0,
            v1,
            -1,
            null
         )
      );
      layer.blitState = state;
   }

   public static void endMainHudFrame() {
      if (hudFrameStartNs != 0L) {
         long dt = System.nanoTime() - hudFrameStartNs;
         FrameWatch.recordHudNs(dt);
         io.github.aeterna.prof.AeternaProfiler.recordHudCaptureNs(dt);
         hudFrameStartNs = 0L;
      }
      activeThisFrame = false;
      if (captureRenderer != null) {
         captureRenderer.endFrame();
      }
   }

   public static void blitEngineerStaticLayer(GuiGraphicsExtractor graphics) {
      if (compositeActiveThisFrame) {
         return;
      }
      blitTarget(ENGINEER_STATIC_LAYER, graphics);
   }

   public static void blitEngineerSlowLayer(GuiGraphicsExtractor graphics) {
      if (compositeActiveThisFrame) {
         return;
      }
      blitTarget(ENGINEER_SLOW_LAYER, graphics);
   }

   public static void blitLayer(int layerId, GuiGraphicsExtractor graphics) {
      if (compositeActiveThisFrame) {
         if (layerId == LAYER_HOTBAR_BARS) {
            blitTarget(COMPOSITE_LAYER, graphics);
         } else if (layerId == LAYER_ENGINEER_HUDS) {
            com.engineerclient.hud.EngineerHudCache.renderLiveMapPlayers(graphics);
         }
         return;
      }
      blitTarget(LAYERS[layerId], graphics);
      if (layerId == LAYER_ENGINEER_HUDS) {
         com.engineerclient.hud.EngineerHudCache.renderLiveMapPlayers(graphics);
      }
   }

   private static void blitTarget(HudLayerTarget layer, GuiGraphicsExtractor graphics) {
      if (layer.target == null || !layer.hasContent || !layer.hasDrawnContent) {
         return;
      }
      enqueueBlit(layer, graphics);
      layer.reuseCount++;
   }

   private static boolean hasBlittable(HudLayerTarget layer) {
      return layer.target != null && layer.hasContent && layer.hasDrawnContent;
   }

   // What blitLayer/blitEngineer*Layer will queue this frame: HudRetainedCacheMixin opens a GUI stratum only for content
   // (each nextStratum allocates a GuiRenderState$Node). Toggle off = always open the stratum (previous behaviour).
   public static boolean willBlitLayer(int layerId) {
      if (!HudWaveStats.zeroAllocFrame) {
         return true;
      }
      if (compositeActiveThisFrame) {
         // composite is blitted in the hotbar slot; the Engineer slot only draws live map markers, which open their own stratum
         return layerId == LAYER_HOTBAR_BARS && hasBlittable(COMPOSITE_LAYER);
      }
      return hasBlittable(LAYERS[layerId]);
   }

   public static boolean willBlitEngineerStatic() {
      return !HudWaveStats.zeroAllocFrame || !compositeActiveThisFrame && hasBlittable(ENGINEER_STATIC_LAYER);
   }

   public static boolean willBlitEngineerSlow() {
      return !HudWaveStats.zeroAllocFrame || !compositeActiveThisFrame && hasBlittable(ENGINEER_SLOW_LAYER);
   }

   // opens a stratum only when content follows; counts the skipped (empty) ones
   public static void stratumIf(GuiGraphicsExtractor graphics, boolean content) {
      if (content) {
         graphics.nextStratum();
      } else {
         HudWaveStats.inc(HudWaveStats.STRATA_SKIPPED);
      }
   }

   // Fresh extractor over the capture-only state. Live elements already queued in the game's GUI state stay there.
   private static GuiGraphicsExtractor beginCapture(Minecraft mc) {
      return beginCapture(mc, true);
   }

   // countLive=false for the tab list, captured mid-frame by design (live elements are expected to be queued already)
   private static GuiGraphicsExtractor beginCapture(Minecraft mc, boolean countLive) {
      if (countLive && ((GuiRenderStateFlag)mc.gameRenderer.gameRenderState().guiRenderState).aeterna$hasSubmittedElements()) {
         liveElementsAtCapture++;
      }
      CAPTURE_STATE.reset();
      int mouseX = (int)mc.mouseHandler.getScaledXPos(mc.getWindow());
      int mouseY = (int)mc.mouseHandler.getScaledYPos(mc.getWindow());
      return new GuiGraphicsExtractor(mc, CAPTURE_STATE, mouseX, mouseY);
   }

   private static GuiRenderer captureRenderer(Minecraft mc) {
      GuiRenderer renderer = captureRenderer;
      if (renderer == null) {
         // same picture-in-picture set as vanilla GameRenderer's GuiRenderer (heads, banners, entities in HUD mods)
         renderer = new GuiRenderer(
            CAPTURE_STATE,
            mc.gameRenderer.featureRenderDispatcher(),
            List.of(
               new GuiEntityRenderer(mc.getEntityRenderDispatcher()),
               new GuiSkinRenderer(),
               new GuiBookModelRenderer(),
               new GuiBannerResultRenderer(mc.getAtlasManager()),
               new GuiProfilerChartRenderer()
            )
         );
         captureRenderer = renderer;
      }
      return renderer;
   }

   public static boolean isCaptureState(Object state) {
      return state == CAPTURE_STATE;
   }

   private static boolean captureLayer(int layerId, Hud hud, DeltaTracker delta, Minecraft mc, int width, int height) {
      HudLayerTarget layer = LAYERS[layerId];
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc);
      capturingLayer = layerId;
      try {
         hud.extractRenderState(graphics, delta);
         return flushCapturedLayer(layer, graphics, gr, width, height);
      } catch (Throwable t) {
         CAPTURE_STATE.reset();
         Aeterna.LOG.warn("RetainedHudCache layer {} capture failed; falling back to live HUD", layerId, t);
         layer.hasContent = false;
         layer.hasDrawnContent = false;
         activeThisFrame = false;
         return false;
      } finally {
         capturingLayer = LAYER_NONE;
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   private static boolean captureEngineerLayer(HudLayerTarget layer, int tier, DeltaTracker delta, Minecraft mc, int width, int height) {
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc);
      capturingLayer = LAYER_ENGINEER_HUDS;
      try {
         long t0 = System.nanoTime();
         com.engineerclient.hud.EngineerHudCache.beginEngineerCapture(tier == com.engineerclient.hud.EngineerHudCache.TIER_STATIC);
         com.adm.features.ModuleManager.INSTANCE.renderForCache(graphics, delta, tier);
         long tExtract = System.nanoTime();
         boolean ok = flushCapturedLayer(layer, graphics, gr, width, height);
         long tFlush = System.nanoTime();
         long totalNs = tFlush - t0;
         if (totalNs > 4_000_000L) {
            Aeterna.LOG.warn(
               "[HUD][SLOW_REBUILD] layer={} totalMs={} extractMs={} flushMs={} topWidget={} widgetMs={}",
               layer.name,
               String.format(java.util.Locale.ROOT, "%.2f", totalNs / 1_000_000.0),
               String.format(java.util.Locale.ROOT, "%.2f", (tExtract - t0) / 1_000_000.0),
               String.format(java.util.Locale.ROOT, "%.2f", (tFlush - tExtract) / 1_000_000.0),
               com.adm.clickgui.HudLayer.INSTANCE.getLastSlowestWidget(),
               String.format(java.util.Locale.ROOT, "%.2f", com.adm.clickgui.HudLayer.INSTANCE.getLastSlowestWidgetNs() / 1_000_000.0)
            );
         }
         return ok;
      } catch (Throwable t) {
         CAPTURE_STATE.reset();
         Aeterna.LOG.warn("RetainedHudCache Engineer layer capture failed; falling back to live HUD", t);
         layer.hasContent = false;
         layer.hasDrawnContent = false;
         activeThisFrame = false;
         return false;
      } finally {
         capturingLayer = LAYER_NONE;
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   private static boolean flushCapturedLayer(
      HudLayerTarget layer, GuiGraphicsExtractor graphics, GameRendererHudAccessor gr, int width, int height
   ) {
      GuiRenderStateFlag stateFlag = (GuiRenderStateFlag)graphics.guiRenderState;
      if (!stateFlag.aeterna$hasSubmittedElements()) {
         layer.hasContent = true;
         layer.hasDrawnContent = false;
         layer.hasTightBounds = false;
         return true;
      }
      if (stateFlag.aeterna$hasTightBounds()) {
         int guiW = graphics.guiWidth();
         int guiH = graphics.guiHeight();
         layer.bx0 = Math.max(0, stateFlag.aeterna$minX() - 1);
         layer.by0 = Math.max(0, stateFlag.aeterna$minY() - 1);
         layer.bx1 = Math.min(guiW, stateFlag.aeterna$maxX() + 1);
         layer.by1 = Math.min(guiH, stateFlag.aeterna$maxY() + 1);
         layer.hasTightBounds = layer.bx0 < layer.bx1 && layer.by0 < layer.by1;
      } else {
         layer.hasTightBounds = false;
      }
      TextureTarget target = layer.target;
      if (target == null || target.width != width || target.height != height) {
         if (target != null) {
            target.destroyBuffers();
         }
         target = new TextureTarget(layer.name, width, height, GpuFormat.RGBA8_UNORM, GpuFormat.D32_FLOAT);
         layer.target = target;
      }

      RenderSystem.getDevice()
         .createCommandEncoder()
         .clearColorAndDepthTextures(target.getColorTexture(), CLEAR_ZERO, target.getDepthTexture(), 1.0);

      gr.aeterna$setMainRenderTarget(target);
      flushing = true;
      captureRenderer(Minecraft.getInstance()).render();
      layer.hasContent = true;
      layer.hasDrawnContent = true;
      layer.rebuildCount++;
      return true;
   }

   private static boolean shouldBypass(Minecraft mc, Hud hud) {
      return !Aeterna.enabled
         || !Aeterna.retainedHud
         || ModCompat.HAS_GNETUM
         || StateVerifier.active
         || mc.level == null
         || mc.player == null
         || hud.isHidden()
         || mc.gui.screen() instanceof LevelLoadingScreen
         || HudEditor.isOpen();
   }

   public static boolean shouldAnimateHearts(
      boolean heartsHidden,
      boolean hasRegen,
      float health,
      float absorption,
      int displayHealth,
      long healthBlinkTime,
      int hudTick
   ) {
      if (heartsHidden) {
         return false;
      }
      if (hasRegen || health + absorption <= 4.0F) {
         return true;
      }
      if (displayHealth != Mth.ceil(health)) {
         return true;
      }
      return healthBlinkTime > hudTick;
   }

   // ---- Hotbar layer fingerprint (per-term; terms attributed on capture) ----
   private static final long[] HOTBAR_TERMS = new long[HudWaveStats.HT_COUNT];
   private static final long[] HOTBAR_TERMS_AT_CAPTURE = new long[HudWaveStats.HT_COUNT];
   private static final long[] STATIC_TERMS = new long[HudWaveStats.ST_COUNT];
   private static final long[] STATIC_TERMS_AT_CAPTURE = new long[HudWaveStats.ST_COUNT];
   // hotbar slots 0-8 + offhand: per-slot state so a stack is only visually re-hashed when its identity or component
   // version changes (Hypixel resends identical stacks constantly; identical resends must not rebuild the layer)
   static final int HOTBAR_SLOTS = 10;
   private static final ItemStack[] SLOT_STACK = new ItemStack[HOTBAR_SLOTS];
   private static final int[] SLOT_VISUAL = new int[HOTBAR_SLOTS];
   private static final int[] SLOT_COMP_VERSION = new int[HOTBAR_SLOTS];
   private static final int[] SLOT_BAR = new int[HOTBAR_SLOTS];
   private static int seenHotbarVersion = Integer.MIN_VALUE;
   private static int currentCrosshairTerm;

   public static long[] hotbarTermsForTest() {
      return HOTBAR_TERMS;
   }

   private static long computeHotbarBarsFingerprint(Minecraft mc, LocalPlayer player, HudStateAccessor hudAcc, int hudTick) {
      long[] t = HOTBAR_TERMS;
      java.util.Arrays.fill(t, 0L);
      int hideMask = PlayerDisplay.vanillaHideMask();
      t[HudWaveStats.HT_MODE] = mix(mix(1L, hideMask), mc.gameMode != null ? mc.gameMode.getPlayerMode().ordinal() : 0);

      if ((hideMask & 2) == 0) {
         float health = player.getHealth();
         float absorption = player.getAbsorptionAmount();
         int displayHealth = hudAcc.aeterna$displayHealth();
         long healthBlinkTime = hudAcc.aeterna$healthBlinkTime();
         boolean hasRegen = player.hasEffect(MobEffects.REGENERATION);
         int heartFx = (player.hasEffect(MobEffects.POISON) ? 1 : 0)
            | (player.hasEffect(MobEffects.WITHER) ? 2 : 0)
            | (player.isFreezing() ? 4 : 0)
            | (hasRegen ? 8 : 0);
         long h = 1L;
         h = mix(h, Mth.ceil(health));
         h = mix(h, Mth.ceil(absorption));
         h = mix(h, Mth.ceil(player.getMaxHealth()));
         h = mix(h, player.hurtTime);
         h = mix(h, displayHealth);
         h = mix(h, heartFx);
         t[HudWaveStats.HT_HEARTS] = h;
         if (shouldAnimateHearts(false, hasRegen, health, absorption, displayHealth, healthBlinkTime, hudTick)) {
            t[HudWaveStats.HT_HEART_ANIM] = hudTick;
         }
      }

      if ((hideMask & 1) == 0) {
         t[HudWaveStats.HT_ARMOR] = mix(1L, player.getArmorValue());
      }

      if ((hideMask & 4) == 0) {
         int foodLevel = player.getFoodData().getFoodLevel();
         float sat = player.getFoodData().getSaturationLevel();
         long h = mix(1L, foodLevel);
         // Vanilla hunger bar only depends on sat <= 0 (jitter) — raw float saturation decay is invisible.
         h = mix(h, sat <= 0.0F ? 1 : 0);
         h = mix(h, player.hasEffect(MobEffects.HUNGER) ? 1 : 0);
         t[HudWaveStats.HT_FOOD] = h;
         if (sat <= 0.0F && hudTick % (foodLevel * 3 + 1) == 0) {
            t[HudWaveStats.HT_FOOD_JITTER] = hudTick;
         }
      }

      t[HudWaveStats.HT_AIR] = mix(mix(1L, player.getAirSupply()), player.getMaxAirSupply());

      if ((hideMask & 8) == 0) {
         // Vanilla XP bar is 182px wide; ignore sub-pixel float jitter.
         t[HudWaveStats.HT_XP] = mix(mix(1L, player.experienceLevel), (int)(player.experienceProgress * 183.0F));
      }

      if (player.getVehicle() instanceof LivingEntity vehicle) {
         long h = mix(1L, vehicle.getId());
         h = mix(h, Float.floatToRawIntBits(vehicle.getHealth()));
         t[HudWaveStats.HT_VEHICLE] = mix(h, Float.floatToRawIntBits(vehicle.getMaxHealth()));
      }

      if ((hideMask & 16) == 0) {
         Inventory inv = player.getInventory();
         t[HudWaveStats.HT_SELECTED] = inv.getSelectedSlot() + 1;
         int highlightTimer = clampToolHighlightTimer(hudAcc.aeterna$toolHighlightTimer());
         long hl = mix(1L, highlightTimer);
         if (highlightTimer > 0) {
            ItemStack stack = hudAcc.aeterna$lastToolHighlight();
            hl = mix(hl, stack != null && !stack.isEmpty() ? stack.getHoverName().hashCode() : 0);
         }
         t[HudWaveStats.HT_HIGHLIGHT] = hl;

         if (HudWaveStats.hotbarVersioning) {
            versionedItemTerms(player, inv, t);
         } else {
            ItemCooldowns cooldowns = player.getCooldowns();
            long h = 1L;
            for (int i = 0; i < 9; i++) {
               h = mixItem(h, inv.getItem(i), cooldowns);
            }
            t[HudWaveStats.HT_ITEMS] = mixItem(h, player.getOffhandItem(), cooldowns);
         }

         if (mc.options.attackIndicator().get() == AttackIndicatorStatus.HOTBAR) {
            t[HudWaveStats.HT_ATTACK] = Math.round(player.getAttackStrengthScale(0.0F) * 16.0F) + 1;
         }
      }
      currentCrosshairTerm = crosshairTerm(mc);
      t[HudWaveStats.HT_CROSSHAIR] = currentCrosshairTerm;
      t[HudWaveStats.HT_POV_HIDE] = povHide ? 1 : 0;

      long h = 0xCBF29CE484222325L;
      for (int i = 0; i < t.length; i++) {
         h = mixLong(h, t[i]);
      }
      return h;
   }

   // Items/cooldown terms without re-hashing stacks every tick: identity + component-version compare per slot (field reads),
   // visual hash only when a slot's stack object or its components changed. HudVersions.hotbar (Inventory.setItem /
   // setSelectedSlot) is the event signal; an identity change without a version bump is counted as a tripwire
   // (hotbarUnversionedChanges) so a missed write path shows up in prof instead of silently going stale.
   private static void versionedItemTerms(LocalPlayer player, Inventory inv, long[] t) {
      int version = HudVersions.hotbar;
      boolean versionMoved = version != seenHotbarVersion;
      if (versionMoved) {
         seenHotbarVersion = version;
         HudWaveStats.inc(HudWaveStats.HOTBAR_VERSION_SEEN);
      }
      ItemCooldowns cooldowns = player.getCooldowns();
      boolean cooling = !((io.github.aeterna.mixin.ItemCooldownsAccessor)cooldowns).aeterna$cooldowns().isEmpty();
      long items = 1L;
      long inPlace = 1L;
      long cd = 0L;
      for (int i = 0; i < HOTBAR_SLOTS; i++) {
         ItemStack s = i < 9 ? inv.getItem(i) : player.getOffhandItem();
         int compVersion = componentVersion(s);
         if (s != SLOT_STACK[i]) {
            if (SLOT_STACK[i] != null && !versionMoved) {
               HudWaveStats.inc(HudWaveStats.HOTBAR_UNVERSIONED);
            }
            int visual = s.isEmpty() ? 0 : GuiItemCache.visualFingerprint(s);
            if (SLOT_STACK[i] != null && visual == SLOT_VISUAL[i]) {
               HudWaveStats.inc(HudWaveStats.HOTBAR_IDENTICAL_RESENDS);
            }
            SLOT_STACK[i] = s;
            SLOT_VISUAL[i] = visual;
            SLOT_COMP_VERSION[i] = compVersion;
            SLOT_BAR[i] = barOf(s);
         } else if (compVersion != SLOT_COMP_VERSION[i] || compVersion < 0 && !s.isEmpty()) {
            // components patched in place (durability, lore...) or untracked component map: re-hash this slot only
            SLOT_COMP_VERSION[i] = compVersion;
            SLOT_VISUAL[i] = s.isEmpty() ? 0 : GuiItemCache.visualFingerprint(s);
            SLOT_BAR[i] = barOf(s);
         }
         items = mix(items, SLOT_VISUAL[i]);
         inPlace = mix(mix(mix(inPlace, s.getCount()), SLOT_BAR[i]), s.getPopTime());
         if (cooling && !s.isEmpty()) {
            float pct = cooldowns.getCooldownPercent(s, 0.0F);
            if (pct > 0.0F) {
               cd = mix(cd, i * 31 + Math.round(pct * 16.0F));
            }
         }
      }
      t[HudWaveStats.HT_ITEMS] = items;
      t[HudWaveStats.HT_ITEMS_IN_PLACE] = inPlace;
      t[HudWaveStats.HT_COOLDOWN] = cd;
   }

   private static int componentVersion(ItemStack stack) {
      return stack.getComponents() instanceof io.github.aeterna.ComponentVersionHolder holder ? holder.aeterna$componentVersion() : -1;
   }

   private static int barOf(ItemStack stack) {
      return stack.isBarVisible() ? (stack.getBarWidth() | (stack.getBarColor() << 4)) : -1;
   }

   static void resetHotbarSlotsForTest() {
      java.util.Arrays.fill(SLOT_STACK, null);
      seenHotbarVersion = Integer.MIN_VALUE;
   }

   private static long mixItem(long h, ItemStack stack, ItemCooldowns cooldowns) {
      if (stack.isEmpty()) {
         return mix(h, 0);
      }
      // Hash visual item identity/components instead of Java object address so identical Hypixel packet replacements don't rebuild hotbar.
      h = mix(h, GuiItemCache.visualFingerprint(stack));
      h = mix(h, stack.getCount());
      h = mix(h, stack.isBarVisible() ? (stack.getBarWidth() | (stack.getBarColor() << 4)) : -1);
      h = mix(h, stack.getPopTime());
      float cd = cooldowns.getCooldownPercent(stack, 0.0F);
      if (cd > 0.0F) {
         h = mix(h, Math.round(cd * 16.0F));
      }
      return h;
   }

   // ---- Static packets layer fingerprint (per-term) ----
   private static long computeStaticPacketsFingerprint(
      Minecraft mc, LocalPlayer player, Hud hud, HudStateAccessor hudAcc, int hudTick
   ) {
      long[] t = STATIC_TERMS;
      java.util.Arrays.fill(t, 0L);
      t[HudWaveStats.ST_SCOREBOARD] = mix(mix(1L, ScoreboardLines.version), ScoreboardLines.hideAll ? 1 : 0);
      long s = mix(1L, ScoreboardLines.settingsMask());
      s = mix(s, ScoreboardNametags.moving ? 1 : 0);
      s = mix(s, Visibility.sidebarBack(0, false));
      s = mix(s, Visibility.sidebarBack(0, true));
      s = mix(s, Visibility.sidebarShadow(false) ? 1 : 0);
      s = mix(s, ScoreboardNametags.sidebarFill(0));

      boolean hideActionBar = Visibility.hidesActionBar();
      boolean hidePotionHud = Visibility.hidesPotionHud();
      s = mix(s, hideActionBar ? 1 : 0);
      s = mix(s, hidePotionHud ? 1 : 0);
      t[HudWaveStats.ST_SETTINGS] = s;
      if (!hideActionBar) {
         int overlayTime = clampOverlayMessageTime(hudAcc.aeterna$overlayMessageTime());
         long a = mix(1L, overlayTime);
         if (overlayTime > 0) {
            net.minecraft.network.chat.Component overlay = hudAcc.aeterna$overlayMessageString();
            a = mix(a, overlay != null ? overlay.hashCode() : 0);
         }
         t[HudWaveStats.ST_ACTIONBAR] = a;
      }
      int titleTime = clampTitleTime(
         hudAcc.aeterna$titleTime(),
         hudAcc.aeterna$titleFadeInTime(),
         hudAcc.aeterna$titleStayTime(),
         hudAcc.aeterna$titleFadeOutTime()
      );
      long title = mix(1L, titleTime);
      if (titleTime > 0) {
         net.minecraft.network.chat.Component tc = hudAcc.aeterna$title();
         net.minecraft.network.chat.Component sc = hudAcc.aeterna$subtitle();
         title = mix(title, tc != null ? tc.hashCode() : 0);
         title = mix(title, sc != null ? sc.hashCode() : 0);
      }
      t[HudWaveStats.ST_TITLE] = title;

      if (!hidePotionHud) {
         var effects = player.getActiveEffects();
         int effectsCount = effects.size();
         long e = mix(1L, effectsCount);
         long blink = 0L;
         if (effectsCount > 0) {
            for (MobEffectInstance eff : effects) {
               if (!eff.showIcon()) {
                  continue;
               }
               e = mix(e, System.identityHashCode(eff.getEffect().value()));
               e = mix(e, eff.getAmplifier());
               e = mix(e, eff.isAmbient() ? 1 : 0);
               if (eff.endsWithin(200)) {
                  // vanilla Hud.extractEffects: blink alpha is a function of the remaining duration in ticks -> per-tick
                  // cadence (was hudTick / 5 = 4 Hz, visibly choppier than vanilla)
                  blink = mix(blink, HudWaveStats.effectsTickBlink ? eff.getDuration() : hudTick / 5);
               }
            }
         }
         t[HudWaveStats.ST_EFFECTS] = e;
         t[HudWaveStats.ST_EFFECTS_BLINK] = blink;
      }

      ChatComponentAccessor chatAcc = (ChatComponentAccessor)hud.getChat();
      List<GuiMessage.Line> chatLines = chatAcc.aeterna$trimmedMessages();
      int chatCount = chatLines.size();
      long c = mix(mix(1L, chatCount), chatAcc.aeterna$chatScrollbarPos());
      if (chatCount > 0) {
         c = mix(c, System.identityHashCode(chatLines.get(0)));
         int check = Math.min(chatCount, 20);
         for (int i = 0; i < check; i++) {
            int age = hudTick - chatLines.get(i).addedTime();
            if (age >= 179 && age <= 205) {
               t[HudWaveStats.ST_CHAT_FADE] = hudTick;
               break;
            }
         }
      }
      t[HudWaveStats.ST_CHAT] = c;
      if (mc.gui.screen() instanceof ChatScreen) {
         t[HudWaveStats.ST_CHAT_SCREEN] = 1L;
      }

      BossHealthOverlayAccessor bossAcc = (BossHealthOverlayAccessor)hud.getBossOverlay();
      Map<UUID, LerpingBossEvent> bossEvents = bossAcc.aeterna$events();
      long b = mix(1L, bossEvents.size());
      if (!bossEvents.isEmpty()) {
         for (LerpingBossEvent event : bossEvents.values()) {
            b = mix(b, event.getId().hashCode());
            // drawn width, not the lerping float: progress animates every frame after a health change
            b = mix(b, net.minecraft.util.Mth.lerpDiscrete(event.getProgress(), 0, 182));
            net.minecraft.network.chat.Component bossName = event.getName();
            b = mix(b, bossName != null ? bossName.hashCode() : 0);
         }
      }
      t[HudWaveStats.ST_BOSS] = b;
      t[HudWaveStats.ST_POV_HIDE] = povHide ? 1 : 0;

      long h = 0x9E3779B97F4A7C15L;
      for (int i = 0; i < t.length; i++) {
         h = mixLong(h, t[i]);
      }
      return h;
   }

   // ---- Crosshair baked into the hotbar capture ----
   private static boolean crosshairBakedThisFrame;
   private static int hotbarCapturedCrosshairTerm;

   public static boolean crosshairBakedThisFrame() {
      return crosshairBakedThisFrame;
   }

   // The static (Aeterna non-inverting) crosshair has no per-frame inputs and sits directly under the hotbar in vanilla's
   // draw order (camera overlays, crosshair, nextStratum, hotbar), so drawing it at the bottom of the hotbar capture keeps
   // the order. Not baked: inverted crosshair, spectators (per-frame hit result), anything attached to the CROSSHAIR root.
   static boolean crosshairBakeable() {
      if (!HudWaveStats.bakeCrosshair || !Aeterna.enabled || Aeterna.dynamicCrosshair) {
         return false;
      }
      if (HudRegistryScan.unavailable() || HudRegistryScan.attached(HudRegistryScan.CROSSHAIR) != 0) {
         return false;
      }
      Minecraft mc = Minecraft.getInstance();
      return mc.gameMode != null && mc.gameMode.getPlayerMode() != net.minecraft.world.level.GameType.SPECTATOR;
   }

   // hotbar term: 0 = not baked, 1 = baked + visible, 2 = baked + hidden (third person / 3D debug crosshair)
   private static int crosshairTerm(Minecraft mc) {
      if (!crosshairBakeable()) {
         return 0;
      }
      boolean visible = mc.options.getCameraType().isFirstPerson()
         && !mc.debugEntries.isCurrentlyEnabled(net.minecraft.client.gui.components.debug.DebugScreenEntries.THREE_DIMENSIONAL_CROSSHAIR);
      return visible ? 1 : 2;
   }

   // during a hotbar capture: draw the crosshair into it when baking
   public static boolean bakeCrosshairIntoCapture() {
      return currentCrosshairTerm != 0;
   }

   // ---- Camera overlays: per-tick plan ----
   private static final net.minecraft.world.entity.EquipmentSlot[] EQUIPMENT_SLOTS = net.minecraft.world.entity.EquipmentSlot.values();
   private static boolean cameraFastPathPlanned;
   private static boolean cameraFastPathThisFrame;

   // vanilla Hud.extractCameraOverlays allocates EquipmentSlot.values() every frame; this shared copy is never mutated
   public static net.minecraft.world.entity.EquipmentSlot[] equipmentSlots() {
      return EQUIPMENT_SLOTS;
   }

   public static boolean cameraFastPath() {
      return cameraFastPathThisFrame;
   }

   // Per tick: does anything besides the vignette need vanilla's per-frame camera-overlay pass? (spyglass, equipped camera
   // overlays such as the carved pumpkin, powder snow, portal/nausea). All inputs change on the client tick.
   private static void planCameraOverlays(Minecraft mc, LocalPlayer player) {
      boolean fast = HudWaveStats.cameraOverlayPlan && !HudRegistryScan.unavailable() && HudRegistryScan.attached(HudRegistryScan.MISC_OVERLAYS) == 0;
      if (fast && mc.options.getCameraType().isFirstPerson()) {
         if (player.isScoping()) {
            fast = false;
         } else {
            for (net.minecraft.world.entity.EquipmentSlot slot : EQUIPMENT_SLOTS) {
               net.minecraft.world.item.equipment.Equippable eq = player.getItemBySlot(slot).get(net.minecraft.core.component.DataComponents.EQUIPPABLE);
               if (eq != null && eq.slot() == slot && eq.cameraOverlay().isPresent()) {
                  fast = false;
                  break;
               }
            }
         }
      }
      if (fast && (player.getTicksFrozen() > 0 || player.portalEffectIntensity > 0.0F || player.oPortalEffectIntensity > 0.0F
         || player.hasEffect(MobEffects.NAUSEA))) {
         fast = false;
      }
      cameraFastPathPlanned = fast;
   }

   // Vignette: a multiply-blended full-screen blit (dst *= 1 - src), so it cannot live in a retained layer; what is cached is
   // vanilla's per-frame work to produce it. Every input of Hud.extractVignette changes on the tick (vignetteBrightness in
   // Hud.tick, camera entity position, world border) or with the GUI size, so the blit vanilla issued is recorded once per key
   // (HudRetainedCacheMixin wraps the blit inside extractVignette while capturing) and replayed on the other frames.
   private static boolean vignetteCapturing;
   private static boolean vignetteHasBlit;
   private static long vignetteKey = Long.MIN_VALUE;
   private static com.mojang.renderpearl.api.pipeline.RenderPipeline vignettePipeline;
   private static net.minecraft.resources.Identifier vignetteTexture;
   private static final int[] VIGNETTE_ARGS = new int[9]; // x, y, uBits, vBits, w, h, texW, texH, color

   public static boolean capturingVignette() {
      return vignetteCapturing;
   }

   public static void recordVignetteBlit(com.mojang.renderpearl.api.pipeline.RenderPipeline pipeline, net.minecraft.resources.Identifier texture,
                                         int x, int y, float u, float v, int w, int h, int texW, int texH, int color) {
      vignettePipeline = pipeline;
      vignetteTexture = texture;
      int[] a = VIGNETTE_ARGS;
      a[0] = x; a[1] = y; a[2] = Float.floatToRawIntBits(u); a[3] = Float.floatToRawIntBits(v); a[4] = w; a[5] = h; a[6] = texW; a[7] = texH; a[8] = color;
      vignetteHasBlit = true;
   }

   private static long vignetteKey(Hud hud, GuiGraphicsExtractor graphics, Minecraft mc, net.minecraft.world.entity.@Nullable Entity camera) {
      long k = hud.getGuiTicks();
      k = k * 31 + graphics.guiWidth();
      k = k * 31 + graphics.guiHeight();
      k = k * 31 + System.identityHashCode(camera);
      k = k * 31 + Float.floatToRawIntBits(hud.vignetteBrightness);
      k = k * 31 + (mc.level != null ? Double.hashCode(mc.level.getWorldBorder().getSize()) : 0);
      return k;
   }

   private static void extractVignetteCached(Hud hud, io.github.aeterna.mixin.HudWaveAccessor acc, GuiGraphicsExtractor graphics, Minecraft mc) {
      net.minecraft.world.entity.Entity camera = mc.getCameraEntity();
      long key = vignetteKey(hud, graphics, mc, camera);
      if (HudWaveStats.vignetteTickCache && key == vignetteKey) {
         if (vignetteHasBlit) {
            int[] a = VIGNETTE_ARGS;
            graphics.blit(vignettePipeline, vignetteTexture, a[0], a[1], Float.intBitsToFloat(a[2]), Float.intBitsToFloat(a[3]), a[4], a[5], a[6], a[7], a[8]);
         }
         HudWaveStats.inc(HudWaveStats.VIGNETTE_REPLAYS);
         return;
      }
      vignetteHasBlit = false;
      vignetteCapturing = true;
      try {
         acc.aeterna$extractVignette(graphics, camera);
      } finally {
         vignetteCapturing = false;
      }
      vignetteKey = key;
      HudWaveStats.inc(HudWaveStats.VIGNETTE_RECOMPUTES);
   }

   // Fast path = exactly what the full path does when only the vignette can be active: vignette (unless EC's No Vignette, the
   // same predicate HudOverlayMixin applies inside vanilla's extractCameraOverlays), then the scope-scale bookkeeping.
   public static void extractCameraFast(Hud hud, GuiGraphicsExtractor graphics, DeltaTracker delta) {
      Minecraft mc = Minecraft.getInstance();
      io.github.aeterna.mixin.HudWaveAccessor acc = (io.github.aeterna.mixin.HudWaveAccessor)hud;
      if (mc.options.vignette().get()) {
         if (com.engineerclient.render.Visibility.drawsVignette()) {
            extractVignetteCached(hud, acc, graphics, mc);
         } else {
            HudWaveStats.inc(HudWaveStats.VIGNETTE_SUPPRESSED);
         }
      }
      float scope = Mth.lerp(0.5F * delta.getGameTimeDeltaTicks(), acc.aeterna$scopeScale(), 1.125F);
      if (mc.options.getCameraType().isFirstPerson()) {
         scope = 0.5F;
      }
      acc.aeterna$setScopeScale(scope);
      HudWaveStats.inc(HudWaveStats.CAMERA_FAST_FRAMES);
   }

   // ---- Tab list layer ----
   // Vanilla PlayerTabOverlay.HealthState: the displayed value catches up once tick - lastUpdateTick > DISPLAY_UPDATE_DELAY
   // (20) and a drop blinks for DECREASE_BLINK_DURATION (20) ticks -> HEARTS objectives animate for at most 21 gui ticks
   // after a score change; derived from those vanilla constants.
   public static final int TAB_HEARTS_ANIM_TICKS = 20 + 1;
   private static long tabFp;
   private static int tabFpTick = Integer.MIN_VALUE;
   private static int tabFpVersion = Integer.MIN_VALUE;
   private static int tabFpWidth = -1;
   private static Object tabFpObjective;
   private static long tabSkinHash;
   private static long tabLastFrame = Long.MIN_VALUE;

   public static void extractTabList(
      net.minecraft.client.gui.components.PlayerTabOverlay tab,
      GuiGraphicsExtractor graphics,
      int screenWidth,
      net.minecraft.world.scores.Scoreboard scoreboard,
      net.minecraft.world.scores.@Nullable Objective objective
   ) {
      if (!HudWaveStats.tabLayer || !activeThisFrame || capturingLayer != LAYER_NONE || cachedWidth <= 0) {
         tab.extractRenderState(graphics, screenWidth, scoreboard, objective);
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      // setVisible(true) on the first visible frame cleared vanilla's heart states: capture right away
      boolean firstVisibleFrame = tabLastFrame != frameCounter - 1;
      tabLastFrame = frameCounter;
      long fp = tabFingerprint(mc, screenWidth, objective);
      HudLayerTarget layer = TAB_LAYER;
      if (firstVisibleFrame || !layer.hasContent || fp != layer.lastFingerprint) {
         if (!captureTab(mc, tab, screenWidth, scoreboard, objective)) {
            tab.extractRenderState(graphics, screenWidth, scoreboard, objective);
            return;
         }
         layer.lastFingerprint = fp;
         HudWaveStats.inc(HudWaveStats.TAB_REBUILDS);
      }
      HudWaveStats.inc(HudWaveStats.TAB_FRAMES);
      blitTarget(layer, graphics);
   }

   private static long tabFingerprint(Minecraft mc, int screenWidth, net.minecraft.world.scores.@Nullable Objective objective) {
      int guiTick = mc.gui.hud.getGuiTicks();
      int version = HudVersions.tab;
      if (guiTick == tabFpTick && version == tabFpVersion && screenWidth == tabFpWidth && objective == tabFpObjective) {
         return tabFp;
      }
      if (version != tabFpVersion) {
         HudWaveStats.inc(HudWaveStats.TAB_VERSION_SEEN);
      }
      tabFpTick = guiTick;
      tabFpVersion = version;
      tabFpWidth = screenWidth;
      tabFpObjective = objective;
      long h = 0x2545F4914F6CDD1DL;
      h = mix(h, version);
      h = mix(h, screenWidth);
      h = mix(h, System.identityHashCode(objective));
      h = mix(h, Visibility.tabSettingsHash());
      h = mix(h, mc.options.getBackgroundColor(553648127));
      // skins finish loading asynchronously (no packet): identity of each listed player's resolved skin, once per tick and
      // only while the tab list is visible
      long skins = 0x9E3779B97F4A7C15L;
      LocalPlayer player = mc.player;
      if (player != null) {
         for (net.minecraft.client.multiplayer.PlayerInfo info : player.connection.getListedOnlinePlayers()) {
            skins = mix(skins, System.identityHashCode(info.getSkin()));
         }
      }
      if (skins != tabSkinHash) {
         if (tabSkinHash != 0L) {
            HudWaveStats.inc(HudWaveStats.TAB_SKIN_CHANGES);
         }
         tabSkinHash = skins;
      }
      h = mixLong(h, skins);
      if (objective != null
         && objective.getRenderType() == net.minecraft.world.scores.criteria.ObjectiveCriteria.RenderType.HEARTS
         && guiTick - HudVersions.tabScoreTick <= TAB_HEARTS_ANIM_TICKS) {
         h = mix(h, guiTick);
         HudWaveStats.inc(HudWaveStats.TAB_HEART_BLINK_TICKS);
      }
      tabFp = h;
      return h;
   }

   private static boolean captureTab(
      Minecraft mc,
      net.minecraft.client.gui.components.PlayerTabOverlay tab,
      int screenWidth,
      net.minecraft.world.scores.Scoreboard scoreboard,
      net.minecraft.world.scores.@Nullable Objective objective
   ) {
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc, false);
      try {
         tab.extractRenderState(graphics, screenWidth, scoreboard, objective);
         return flushCapturedLayer(TAB_LAYER, graphics, gr, cachedWidth, cachedHeight);
      } catch (Throwable t) {
         CAPTURE_STATE.reset();
         Aeterna.LOG.warn("RetainedHudCache tab list capture failed; drawing it live", t);
         TAB_LAYER.hasContent = false;
         TAB_LAYER.hasDrawnContent = false;
         return false;
      } finally {
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   private static long mix(long h, int val) {
      h ^= (val & 0xFFFFFFFFL);
      h *= 0x100000001B3L;
      return h;
   }

   private static long mixLong(long h, long val) {
      h ^= val;
      h *= 0x100000001B3L;
      return h;
   }
}
