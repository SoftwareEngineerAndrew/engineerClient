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
      com.engineerclient.hud.EngineerHudCache.clearLiveMapPlayers();
   }

   public static void destroy() {
      for (int i = 0; i < LAYER_COUNT; i++) {
         LAYERS[i].destroyTarget();
      }
      ENGINEER_STATIC_LAYER.destroyTarget();
      ENGINEER_SLOW_LAYER.destroyTarget();
      COMPOSITE_LAYER.destroyTarget();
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

   // called @HEAD Hud.extractRenderState (live pass); layer captures run on CAPTURE_STATE, never the live GUI state
   public static void beginMainHudFrame(Hud hud, GuiGraphicsExtractor mainGraphics, DeltaTracker delta) {
      Minecraft mc = Minecraft.getInstance();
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

      long hotbarFp;
      if (!LAYERS[LAYER_HOTBAR_BARS].hasContent || hudTick != lastHotbarFpTick) {
         hotbarFp = computeHotbarBarsFingerprint(mc, player, hudAcc, hudTick);
         lastHotbarFp = hotbarFp;
         lastHotbarFpTick = hudTick;
      } else {
         hotbarFp = lastHotbarFp;
      }
      boolean hotbarDirty = !LAYERS[LAYER_HOTBAR_BARS].hasContent || hotbarFp != LAYERS[LAYER_HOTBAR_BARS].lastFingerprint;

      long staticFp;
      if (!LAYERS[LAYER_STATIC_PACKETS].hasContent || hudTick != lastStaticFpTick) {
         staticFp = computeStaticPacketsFingerprint(mc, player, hud, hudAcc, hudTick);
         lastStaticFp = staticFp;
         lastStaticFpTick = hudTick;
      } else {
         staticFp = lastStaticFp;
      }
      boolean staticDirty = !LAYERS[LAYER_STATIC_PACKETS].hasContent || staticFp != LAYERS[LAYER_STATIC_PACKETS].lastFingerprint;

      boolean thirdPartyDirty = shouldRebuildThirdPartyModHuds(
         LAYERS[LAYER_THIRD_PARTY_MOD_HUDS].hasContent,
         hudTick,
         LAYERS[LAYER_THIRD_PARTY_MOD_HUDS].lastTick,
         player.getSleepTimer() > 0
      );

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
            if (layer.hasDrawnContent) {
               int mask = SCHEDULE_MASKS[pick];
               FrameWatch.recordHudRebuild(mask);
               io.github.aeterna.prof.AeternaProfiler.recordHudRebuild(mask);
            }
         }
      }

      if (activeThisFrame) {
         boolean preferDirectTight = shouldPreferDirectTightBlits(width, height, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
         if (!preferDirectTight && (anyRebuilt || !COMPOSITE_LAYER.hasContent)) {
            rebuildComposite(mc, width, height);
         }
         compositeActiveThisFrame = !preferDirectTight
            && COMPOSITE_LAYER.hasContent
            && COMPOSITE_LAYER.hasDrawnContent
            && !com.engineerclient.hud.EngineerHudCache.hasActiveOverlay();
      } else {
         compositeActiveThisFrame = false;
      }
   }

   // Bypass composite only when <= 2 active layers exist; with >= 3 layers, 1 composite blit
   // avoids 4-6 separate swapchain texture/pipeline binds per frame.
   private static boolean shouldPreferDirectTightBlits(int fbW, int fbH, int guiW, int guiH) {
      if (guiW <= 0 || guiH <= 0 || com.engineerclient.hud.EngineerHudCache.hasActiveOverlay()) {
         return false;
      }
      int activeLayers = 0;

      for (int i = 0; i <= LAYER_STATIC_PACKETS + 2; i++) {
         HudLayerTarget t = (i < LAYER_COUNT) ? LAYERS[i] : (i == LAYER_COUNT ? ENGINEER_STATIC_LAYER : ENGINEER_SLOW_LAYER);
         if (!t.hasContent || !t.hasDrawnContent) {
            continue;
         }
         activeLayers++;
         if (activeLayers > 2) {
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
      int x0 = 0;
      int y0 = 0;
      int x1 = guiW;
      int y1 = guiH;
      float u0 = 0.0F;
      float u1 = 1.0F;
      float v0 = 1.0F;
      float v1 = 0.0F;
      if (layer.hasTightBounds && guiW > 0 && guiH > 0) {
         x0 = Math.max(0, Math.min(guiW, layer.bx0));
         y0 = Math.max(0, Math.min(guiH, layer.by0));
         x1 = Math.max(0, Math.min(guiW, layer.bx1));
         y1 = Math.max(0, Math.min(guiH, layer.by1));
         if (x0 >= x1 || y0 >= y1) {
            return;
         }
         u0 = (float)x0 / (float)guiW;
         u1 = (float)x1 / (float)guiW;
         v0 = 1.0F - (float)y0 / (float)guiH;
         v1 = 1.0F - (float)y1 / (float)guiH;
      }
      GpuSampler sampler = RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST);
      graphics.guiRenderState.addGuiElement(
         new BlitRenderState(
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

   // Fresh extractor over the capture-only state. Live elements already queued in the game's GUI state stay there.
   private static GuiGraphicsExtractor beginCapture(Minecraft mc) {
      if (((GuiRenderStateFlag)mc.gameRenderer.gameRenderState().guiRenderState).aeterna$hasSubmittedElements()) {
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

   private static long computeHotbarBarsFingerprint(Minecraft mc, LocalPlayer player, HudStateAccessor hudAcc, int hudTick) {
      long h = 0xCBF29CE484222325L;
      int hideMask = PlayerDisplay.vanillaHideMask();
      h = mix(h, hideMask);
      h = mix(h, mc.gameMode != null ? mc.gameMode.getPlayerMode().ordinal() : 0);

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

         h = mix(h, Mth.ceil(health));
         h = mix(h, Mth.ceil(absorption));
         h = mix(h, Mth.ceil(player.getMaxHealth()));
         h = mix(h, player.hurtTime);
         h = mix(h, displayHealth);
         h = mix(h, heartFx);
         if (shouldAnimateHearts(false, hasRegen, health, absorption, displayHealth, healthBlinkTime, hudTick)) {
            h = mix(h, hudTick);
         }
      }

      if ((hideMask & 1) == 0) {
         h = mix(h, player.getArmorValue());
      }

      if ((hideMask & 4) == 0) {
         int foodLevel = player.getFoodData().getFoodLevel();
         float sat = player.getFoodData().getSaturationLevel();
         h = mix(h, foodLevel);
         // Vanilla hunger bar only depends on sat <= 0 (jitter) — raw float saturation decay is invisible.
         h = mix(h, sat <= 0.0F ? 1 : 0);
         h = mix(h, player.hasEffect(MobEffects.HUNGER) ? 1 : 0);
         if (sat <= 0.0F && hudTick % (foodLevel * 3 + 1) == 0) {
            h = mix(h, hudTick);
         }
      }

      h = mix(h, player.getAirSupply());
      h = mix(h, player.getMaxAirSupply());

      if ((hideMask & 8) == 0) {
         h = mix(h, player.experienceLevel);
         // Vanilla XP bar is 182px wide; ignore sub-pixel float jitter.
         h = mix(h, (int)(player.experienceProgress * 183.0F));
      }

      if (player.getVehicle() instanceof LivingEntity vehicle) {
         h = mix(h, vehicle.getId());
         h = mix(h, Float.floatToRawIntBits(vehicle.getHealth()));
         h = mix(h, Float.floatToRawIntBits(vehicle.getMaxHealth()));
      }

      if ((hideMask & 16) == 0) {
         Inventory inv = player.getInventory();
         h = mix(h, inv.getSelectedSlot());
         int highlightTimer = clampToolHighlightTimer(hudAcc.aeterna$toolHighlightTimer());
         h = mix(h, highlightTimer);
         if (highlightTimer > 0) {
            ItemStack hl = hudAcc.aeterna$lastToolHighlight();
            h = mix(h, hl != null && !hl.isEmpty() ? hl.getHoverName().hashCode() : 0);
         }

         ItemCooldowns cooldowns = player.getCooldowns();
         for (int i = 0; i < 9; i++) {
            ItemStack stack = inv.getItem(i);
            h = mixItem(h, stack, cooldowns);
         }
         h = mixItem(h, player.getOffhandItem(), cooldowns);

         if (mc.options.attackIndicator().get() == AttackIndicatorStatus.HOTBAR) {
            h = mix(h, Math.round(player.getAttackStrengthScale(0.0F) * 16.0F));
         }
      }
      return h;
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

   private static long computeStaticPacketsFingerprint(
      Minecraft mc, LocalPlayer player, Hud hud, HudStateAccessor hudAcc, int hudTick
   ) {
      long h = 0x9E3779B97F4A7C15L;
      h = mix(h, ScoreboardLines.version);
      h = mix(h, ScoreboardLines.settingsMask());
      h = mix(h, ScoreboardLines.hideAll ? 1 : 0);
      h = mix(h, ScoreboardNametags.moving ? 1 : 0);
      h = mix(h, Visibility.sidebarBack(0, false));
      h = mix(h, Visibility.sidebarBack(0, true));
      h = mix(h, Visibility.sidebarShadow(false) ? 1 : 0);
      h = mix(h, ScoreboardNametags.sidebarFill(0));

      boolean hideActionBar = Visibility.hidesActionBar();
      boolean hidePotionHud = Visibility.hidesPotionHud();
      h = mix(h, hideActionBar ? 1 : 0);
      h = mix(h, hidePotionHud ? 1 : 0);
      if (!hideActionBar) {
         int overlayTime = clampOverlayMessageTime(hudAcc.aeterna$overlayMessageTime());
         h = mix(h, overlayTime);
         if (overlayTime > 0) {
            net.minecraft.network.chat.Component overlay = hudAcc.aeterna$overlayMessageString();
            h = mix(h, overlay != null ? overlay.hashCode() : 0);
         }
      }
      int titleTime = clampTitleTime(
         hudAcc.aeterna$titleTime(),
         hudAcc.aeterna$titleFadeInTime(),
         hudAcc.aeterna$titleStayTime(),
         hudAcc.aeterna$titleFadeOutTime()
      );
      h = mix(h, titleTime);
      if (titleTime > 0) {
         net.minecraft.network.chat.Component title = hudAcc.aeterna$title();
         net.minecraft.network.chat.Component subtitle = hudAcc.aeterna$subtitle();
         h = mix(h, title != null ? title.hashCode() : 0);
         h = mix(h, subtitle != null ? subtitle.hashCode() : 0);
      }

      if (!hidePotionHud) {
         var effects = player.getActiveEffects();
         int effectsCount = effects.size();
         h = mix(h, effectsCount);
         if (effectsCount > 0) {
            for (MobEffectInstance eff : effects) {
               if (!eff.showIcon()) {
                  continue;
               }
               h = mix(h, System.identityHashCode(eff.getEffect().value()));
               h = mix(h, eff.getAmplifier());
               h = mix(h, eff.isAmbient() ? 1 : 0);
               if (eff.endsWithin(200)) {
                  h = mix(h, hudTick / 5);
               }
            }
         }
      }

      ChatComponentAccessor chatAcc = (ChatComponentAccessor)hud.getChat();
      List<GuiMessage.Line> chatLines = chatAcc.aeterna$trimmedMessages();
      int chatCount = chatLines.size();
      h = mix(h, chatCount);
      h = mix(h, chatAcc.aeterna$chatScrollbarPos());
      if (chatCount > 0) {
         h = mix(h, System.identityHashCode(chatLines.get(0)));
         int check = Math.min(chatCount, 20);
         for (int i = 0; i < check; i++) {
            int age = hudTick - chatLines.get(i).addedTime();
            if (age >= 179 && age <= 205) {
               h = mix(h, hudTick);
               break;
            }
         }
      }
      if (mc.gui.screen() instanceof ChatScreen) {
         h = mix(h, 1);
      }

      BossHealthOverlayAccessor bossAcc = (BossHealthOverlayAccessor)hud.getBossOverlay();
      Map<UUID, LerpingBossEvent> bossEvents = bossAcc.aeterna$events();
      h = mix(h, bossEvents.size());
      if (!bossEvents.isEmpty()) {
         for (LerpingBossEvent event : bossEvents.values()) {
            h = mix(h, event.getId().hashCode());
            // drawn width, not the lerping float: progress animates every frame after a health change
            h = mix(h, net.minecraft.util.Mth.lerpDiscrete(event.getProgress(), 0, 182));
            net.minecraft.network.chat.Component bossName = event.getName();
            h = mix(h, bossName != null ? bossName.hashCode() : 0);
         }
      }
      return h;
   }

   private static long mix(long h, int val) {
      h ^= (val & 0xFFFFFFFFL);
      h *= 0x100000001B3L;
      return h;
   }
}
