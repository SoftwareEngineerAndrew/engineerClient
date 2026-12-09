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
// instant), THIRD_PARTY_MOD_HUDS (once per HUD tick, per frame while its content moves between ticks: ThirdPartyCadence), ENGINEER_HUDS (EngineerHudCache events; Dungeon Map markers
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
      // Content hash of the extracted capture that produced the target's pixels (GuiContentHasher); valid only when the
      // capture had no volatile element. A capture hashing equal skips the flush and the composite.
      long contentHash;
      boolean contentHashValid;
      // target was created with a D32 depth attachment (only when a captured element's pipeline wants depth)
      boolean targetHasDepth;
      long compared;
      long unchanged;
      long emptySkips;
      long changed;
      long volatileFlushes;
      long depthFlushes;
      long allocs;
      // content changes in the current 1 s window / last window's rate; excluded = blitted directly, outside the composite
      int windowChanges;
      int churnPerSec;
      boolean excluded;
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
      // Tile occupancy of the captured content (GuiTileMask), copied at capture commit; valid only with hasTightBounds.
      long @Nullable [] tiles;
      boolean hasTiles;
      int tileSize;
      int tileCols;
      int tileRows;
      int tileWords;
      long tileVersion;
      // cached run-rect blit elements (tile path): one per merged rect, same texture = one batched draw
      @Nullable BlitRenderState[] blitRects;
      int blitRectCount;
      long blitTileVersion = -1L;
      boolean blitTiled;
      long blitTileArea;
      long blitBboxArea;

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
         this.contentHashValid = false;
         this.targetHasDepth = false;
         this.blitState = null;
         this.blitView = null;
         this.blitRectCount = 0;
         this.hasTiles = false;
      }

      // device memory held by this target: RGBA8 colour + optional D32 depth
      long bytes() {
         TextureTarget t = this.target;
         return t == null ? 0L : (long)t.width * t.height * (this.targetHasDepth ? 8L : 4L);
      }

      String shortName() {
         return this.name.substring(this.name.indexOf(':') + 5);
      }
   }

   // flushCapturedLayer / capture results
   static final int CAPTURE_FAILED = 0;
   static final int CAPTURE_UNCHANGED = 1;
   static final int CAPTURE_CHANGED = 2;

   // Change probe of third-party elements attached to roots drawn inside a layer capture (never a real layer)
   public static final int LAYER_PROBE = -2;

   // Why the retained cache is bypassed this frame (HUD Engine HUD / prof). The first three never end on their own
   // (engine off, HUD Caching off, Gnetum installed): retained targets are freed there. The rest are short (warps, F1,
   // HUD editor) and keep the targets so returning to gameplay doesn't re-allocate them in one frame.
   static final int BYPASS_NONE = 0;
   static final int BYPASS_ENGINE_OFF = 1;
   static final int BYPASS_HUD_CACHING_OFF = 2;
   static final int BYPASS_GNETUM = 3;
   static final int BYPASS_STATE_VERIFIER = 4;
   static final int BYPASS_NO_WORLD = 5;
   static final int BYPASS_HUD_HIDDEN = 6;
   static final int BYPASS_LOADING_SCREEN = 7;
   static final int BYPASS_HUD_EDITOR = 8;
   static final String[] BYPASS_NAMES = {"none", "engineOff", "hudCachingOff", "gnetum", "stateVerifier", "noWorld", "hudHidden", "loadingScreen", "hudEditor"};
   private static int currentBypass;
   private static String lastFreedReason = "-";
   private static long lastFreedBytes;

   static boolean isPersistentBypass(int reason) {
      return reason == BYPASS_ENGINE_OFF || reason == BYPASS_HUD_CACHING_OFF || reason == BYPASS_GNETUM;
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
            "\"%s\": {\"rebuilds\": %d, \"avgWaitMs\": %.3f, \"maxWaitMs\": %.3f, \"starvedFrames\": %d, \"compared\": %d, \"unchanged\": %d,"
               + " \"emptySkips\": %d, \"changed\": %d, \"volatileFlushes\": %d, \"depthFlushes\": %d, \"churnPerSec\": %d, \"excluded\": %b,"
               + " \"bytes\": %d, \"depth\": %b, \"allocs\": %d}",
            t.name.substring(t.name.indexOf(':') + 1),
            t.waitedRebuilds,
            t.waitedRebuilds == 0L ? 0.0 : t.waitNsTotal / 1_000_000.0 / t.waitedRebuilds,
            t.waitNsMax / 1_000_000.0,
            t.starvedFrames,
            t.compared,
            t.unchanged,
            t.emptySkips,
            t.changed,
            t.volatileFlushes,
            t.depthFlushes,
            t.churnPerSec,
            t.excluded,
            t.bytes(),
            t.targetHasDepth,
            t.allocs
         ));
      }
      return sb.append(", \"liveElementsAtCapture\": ").append(liveElementsAtCapture)
         .append(", \"compositeMask\": ").append(compositeMask)
         .append(", \"unhookedAddCaptures\": ").append(unhookedAddCaptures)
         .append(", \"targets\": ").append(targetsJson())
         .append('}').toString();
   }

   public static void resetSchedulerStats() {
      for (HudLayerTarget t : SCHEDULE_ORDER) {
         t.waitNsTotal = 0L;
         t.waitNsMax = 0L;
         t.waitedRebuilds = 0L;
         t.starvedFrames = 0L;
         t.compared = 0L;
         t.unchanged = 0L;
         t.emptySkips = 0L;
         t.changed = 0L;
         t.volatileFlushes = 0L;
         t.depthFlushes = 0L;
         t.allocs = 0L;
      }
      liveElementsAtCapture = 0L;
   }

   // ---- retained VRAM (HUD Engine HUD line 4 / prof) ----
   private static final HudLayerTarget[] ALL_TARGETS = {
      LAYERS[LAYER_HOTBAR_BARS], LAYERS[LAYER_THIRD_PARTY_MOD_HUDS], ENGINEER_STATIC_LAYER, ENGINEER_SLOW_LAYER, LAYERS[LAYER_ENGINEER_HUDS],
      LAYERS[LAYER_STATIC_PACKETS], TAB_LAYER, COMPOSITE_LAYER
   };

   public static long retainedBytes() {
      long sum = 0L;
      for (HudLayerTarget t : ALL_TARGETS) {
         sum += t.bytes();
      }
      return sum;
   }

   // what the same targets would hold with the previous RGBA8 + D32 layout (for the overlay's "saved" figure)
   public static long retainedBytesWithDepth() {
      long sum = 0L;
      for (HudLayerTarget t : ALL_TARGETS) {
         TextureTarget tt = t.target;
         if (tt != null) {
            sum += (long)tt.width * tt.height * 8L;
         }
      }
      return sum;
   }

   private static boolean anyTargetAllocated() {
      for (HudLayerTarget t : ALL_TARGETS) {
         if (t.target != null) {
            return true;
         }
      }
      return captureRenderer != null;
   }

   public static String targetsJson() {
      StringBuilder sb = new StringBuilder(256).append('{');
      for (HudLayerTarget t : ALL_TARGETS) {
         sb.append('"').append(t.shortName()).append("\": {\"bytes\": ").append(t.bytes()).append(", \"depth\": ").append(t.targetHasDepth).append("}, ");
      }
      return sb.append("\"totalBytes\": ").append(retainedBytes())
         .append(", \"captureRenderer\": ").append(captureRenderer != null)
         .append(", \"bypassReason\": \"").append(BYPASS_NAMES[currentBypass]).append('"')
         .append(", \"lastFreedReason\": \"").append(lastFreedReason).append('"')
         .append(", \"lastFreedBytes\": ").append(lastFreedBytes)
         .append('}').toString();
   }

   private static final String[] SHORT = {"hot", "tp", "es", "sl", "eng", "st"};

   // 1 Hz overlay lines (allocation is fine at that cadence)
   public static String vramLine() {
      StringBuilder sb = new StringBuilder(160).append("VRAM ").append(HudWaveStats.fmtBytes(retainedBytes()))
         .append(" (was ").append(HudWaveStats.fmtBytes(retainedBytesWithDepth())).append(" w/ depth) |");
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         HudLayerTarget t = SCHEDULE_ORDER[i];
         sb.append(' ').append(SHORT[i]).append(' ').append(HudWaveStats.fmtBytes(t.bytes()));
         if (t.targetHasDepth) {
            sb.append("+D");
         }
      }
      sb.append(" tab ").append(HudWaveStats.fmtBytes(TAB_LAYER.bytes())).append(" comp ").append(HudWaveStats.fmtBytes(COMPOSITE_LAYER.bytes()));
      sb.append(" | bypass ").append(BYPASS_NAMES[currentBypass]).append(" freed ").append(lastFreedReason).append(' ')
         .append(HudWaveStats.fmtBytes(lastFreedBytes)).append(" | add-hook tripwire ").append(unhookedAddCaptures);
      return sb.toString();
   }

   public static String churnLine() {
      StringBuilder sb = new StringBuilder(160).append("Churn/s");
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         HudLayerTarget t = SCHEDULE_ORDER[i];
         sb.append(' ').append(SHORT[i]).append(' ').append(t.churnPerSec);
         if (t.excluded) {
            sb.append('*');
         }
      }
      sb.append(" (limit ").append(io.github.aeterna.Tunables.hudCompositeChurnLimit).append("/s, direct<=")
         .append(io.github.aeterna.Tunables.hudDirectBlitMaxLayers).append(" layers, * = outside composite) | comp mask ");
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         sb.append((compositeMask & (1 << i)) != 0 ? SHORT[i].charAt(0) : '-');
      }
      appendCadence(sb);
      return sb.toString();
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
      TP_CADENCE.reset();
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
      ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
      CAPTURE_STATE.reset();
      if (captureRenderer != null) {
         captureRenderer.close();
         captureRenderer = null;
      }
      compositeMask = 0;
      compositeFirst = -1;
      compositeBuiltMask = 0;
      compositeActiveThisFrame = false;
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
      int reason = bypassReason(mc, hud);
      currentBypass = reason;
      if (reason != BYPASS_NONE) {
         // Keep offscreen TextureTargets alive across brief bypasses (warps, loading screens, F1, HUD editor) so returning
         // to gameplay doesn't re-allocate them in one frame. Persistent bypasses (engine off, HUD Caching off, Gnetum)
         // free every target and the capture renderer: nothing will draw from them until the setting changes back.
         boolean persistent = HudWaveStats.freeTargetsWhenOff ? isPersistentBypass(reason) : !Aeterna.enabled;
         if (persistent) {
            if (anyTargetAllocated() || cachedWidth != -1) {
               long bytes = retainedBytes();
               destroy();
               lastFreedReason = BYPASS_NAMES[reason];
               lastFreedBytes = bytes;
               HudWaveStats.inc(HudWaveStats.TARGETS_FREED);
               Aeterna.LOG.info("[HUD][TARGETS_FREED] reason={} bytes={} captureRendererClosed=true", BYPASS_NAMES[reason], bytes);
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
         hotbarFp = computeHotbarBarsFingerprint(mc, player, hudAcc, hudTick, delta);
         lastHotbarFp = hotbarFp;
         lastHotbarFpTick = hudTick;
         hotbarFpPovHide = povHide;
      } else {
         hotbarFp = lastHotbarFp;
      }
      boolean hotbarDirty = !LAYERS[LAYER_HOTBAR_BARS].hasContent || hotbarFp != LAYERS[LAYER_HOTBAR_BARS].lastFingerprint;

      long staticFp;
      if (!LAYERS[LAYER_STATIC_PACKETS].hasContent || hudTick != lastStaticFpTick || povHide != staticFpPovHide) {
         staticFp = computeStaticPacketsFingerprint(mc, player, hud, hudAcc, hudTick, delta);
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
         int cadenceBefore = TP_CADENCE.mode();
         TP_CADENCE.idle(hudTick);
         noteCadence(cadenceBefore, hudTick);
      } else {
         // without the content hash a capture always reads as changed: adaptive cadence has nothing to measure
         int before = TP_CADENCE.mode();
         thirdPartyDirty = TP_CADENCE.wantsCapture(
            adaptiveThirdPartyOn(),
            LAYERS[LAYER_THIRD_PARTY_MOD_HUDS].hasContent,
            hudTick,
            LAYERS[LAYER_THIRD_PARTY_MOD_HUDS].lastTick,
            sleeping,
            io.github.aeterna.Tunables.hudThirdPartyQuietTicks
         );
         noteCadence(before, hudTick);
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

      // bit per schedule index whose retained pixels changed this frame (a flush ran; content differed or first build)
      int changedMask = 0;
      if (pick >= 0) {
         HudLayerTarget layer = order[pick];
         long dirtySince = since[pick];
         boolean firstBuild = !layer.hasContent;
         int result = switch (pick) {
            case 0 -> captureLayer(LAYER_HOTBAR_BARS, hud, delta, mc, width, height);
            case 1 -> captureLayer(LAYER_THIRD_PARTY_MOD_HUDS, hud, delta, mc, width, height);
            case 2 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_STATIC, delta, mc, width, height);
            case 3 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_SLOW, delta, mc, width, height);
            case 4 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_FAST, delta, mc, width, height);
            default -> captureLayer(LAYER_STATIC_PACKETS, hud, delta, mc, width, height);
         };
         if (result != CAPTURE_FAILED) {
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
            HudWaveStats.inc(REBUILD_COUNTERS[pick]);
            if (pick == 1 && !sleeping && adaptiveThirdPartyOn()) {
               int before = TP_CADENCE.mode();
               TP_CADENCE.onCapture(hudTick, result == CAPTURE_CHANGED, lastCaptureVolatile, io.github.aeterna.Tunables.hudThirdPartyProbeTicks);
               noteCadence(before, hudTick);
            }
            if (pick == 0) {
               // an unchanged capture has the same pixels as the new one, crosshair included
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
            if (result == CAPTURE_CHANGED) {
               changedMask |= 1 << pick;
               layer.windowChanges++;
               if (layer.hasDrawnContent) {
                  int mask = SCHEDULE_MASKS[pick];
                  FrameWatch.recordHudRebuild(mask);
                  io.github.aeterna.prof.AeternaProfiler.recordHudRebuild(mask);
               }
            }
         }
      }
      rollChurnWindow(nowNs);

      if (activeThisFrame) {
         boolean overlayActive = com.engineerclient.hud.EngineerHudCache.hasActiveOverlay();
         int drawn = 0;
         int excluded = 0;
         for (int i = 0; i < order.length; i++) {
            if (hasBlittable(order[i])) {
               drawn |= 1 << i;
            }
            if (order[i].excluded) {
               excluded |= 1 << i;
            }
         }
         // an active full-screen overlay sits between the third-party and Engineer layers: no composite that frame
         int mask = overlayActive ? 0 : planCompositeRun(drawn, HudWaveStats.splitChurnLayers ? excluded : 0, order.length);
         boolean rebuilt = false;
         if (mask != 0 && (mask != compositeBuiltMask || (changedMask & (mask | compositeBuiltMask)) != 0 || !COMPOSITE_LAYER.hasContent)) {
            compositeBuiltMask = rebuildComposite(mc, width, height, mask) ? mask : 0;
            rebuilt = true;
            HudWaveStats.inc(HudWaveStats.REBUILD_COMPOSITE);
         } else if (pick >= 0) {
            // a capture ran without touching the composite (unchanged content, or the layer is blitted directly)
            HudWaveStats.inc(HudWaveStats.COMPOSITE_SKIPS);
         }
         compositeMask = mask;
         compositeFirst = mask == 0 ? -1 : Integer.numberOfTrailingZeros(mask);
         compositeActiveThisFrame = mask != 0 && compositeBuiltMask == mask && COMPOSITE_LAYER.hasContent && COMPOSITE_LAYER.hasDrawnContent;
         if (compositeActiveThisFrame && (excluded & drawn) != 0 && HudWaveStats.splitChurnLayers) {
            HudWaveStats.inc(HudWaveStats.COMPOSITE_SPLIT_FRAMES);
         }
         if (rebuilt && compositeLogBudget > 0 && mask != lastLoggedCompositeMask) {
            compositeLogBudget--;
            lastLoggedCompositeMask = mask;
            Aeterna.LOG.info("[HUD][COMPOSITE_PLAN] mask={} drawn={} excluded={} first={}", Integer.toBinaryString(mask), Integer.toBinaryString(drawn),
               Integer.toBinaryString(excluded), compositeFirst);
         }
         // live crosshair skipped only while the blitted hotbar layer was captured with the same crosshair state
         crosshairBakedThisFrame = currentCrosshairTerm != 0
            && hotbarCapturedCrosshairTerm == currentCrosshairTerm
            && LAYERS[LAYER_HOTBAR_BARS].hasContent;
      } else {
         compositeActiveThisFrame = false;
         compositeMask = 0;
         compositeFirst = -1;
         crosshairBakedThisFrame = false;
         cameraFastPathThisFrame = false;
      }
   }

   // ---- composite planning ----
   // The composite merges one run of consecutive (z-order) schedule layers into a single target blitted in the slot of
   // the run's first drawn layer. Layers whose content changes often (churnPerSec >= Tunables.hudCompositeChurnLimit) split the runs:
   // they are blitted directly with tight bounds, so their per-tick changes never re-composite the stable layers. Only
   // the run with the most drawn layers is composited, and only when that is worth a target (compositePaysOff); with the
   // default threshold (> 2 layers of 6) at most one run can qualify, and only the best run is ever composited, so one
   // composite target is enough at any threshold.
   private static int compositeMask;
   private static int compositeFirst = -1;
   private static int compositeBuiltMask;
   private static int compositeLogBudget = 64;
   private static int lastLoggedCompositeMask = -1;
   private static long churnWindowStartNs;

   // The original composite rule: more than Tunables.hudDirectBlitMaxLayers (2) drawn layers -> 1 composite blit instead of
   // per-layer blits (guessed, tunable under Render Engine > Tuning).
   static boolean compositePaysOff(int drawnLayers) {
      return drawnLayers > io.github.aeterna.Tunables.hudDirectBlitMaxLayers;
   }

   // Pure: drawn/excluded are bitmasks over schedule indices [0, n). Returns the drawn layers of the best run, or 0.
   static int planCompositeRun(int drawn, int excluded, int n) {
      int bestMask = 0;
      int bestCount = 0;
      int runMask = 0;
      for (int i = 0; i <= n; i++) {
         if (i == n || (excluded & (1 << i)) != 0) {
            int runDrawn = runMask & drawn;
            int count = Integer.bitCount(runDrawn);
            if (count > bestCount) {
               bestCount = count;
               bestMask = runDrawn;
            }
            runMask = 0;
         } else {
            runMask |= 1 << i;
         }
      }
      return compositePaysOff(bestCount) ? bestMask : 0;
   }

   // 1 s window of content changes per schedule layer -> churnPerSec and the excluded flag
   private static void rollChurnWindow(long nowNs) {
      if (churnWindowStartNs == 0L) {
         churnWindowStartNs = nowNs;
         return;
      }
      long elapsed = nowNs - churnWindowStartNs;
      if (elapsed < 1_000_000_000L) {
         return;
      }
      churnWindowStartNs = nowNs;
      int limit = io.github.aeterna.Tunables.hudCompositeChurnLimit;
      for (HudLayerTarget t : SCHEDULE_ORDER) {
         t.churnPerSec = (int)Math.round(t.windowChanges * 1e9 / elapsed);
         t.windowChanges = 0;
         boolean ex = HudWaveStats.splitChurnLayers && limit > 0 && t.churnPerSec >= limit;
         if (ex != t.excluded) {
            t.excluded = ex;
            Aeterna.LOG.info("[HUD][CHURN_SPLIT] layer={} changesPerSec={} limit={} outsideComposite={}", t.name, t.churnPerSec, limit, ex);
         }
      }
   }

   private static final int[] REBUILD_COUNTERS = {
      HudWaveStats.REBUILD_HOTBAR, HudWaveStats.REBUILD_THIRD_PARTY, HudWaveStats.REBUILD_ENG_STATIC, HudWaveStats.REBUILD_ENG_SLOW,
      HudWaveStats.REBUILD_ENG_FAST, HudWaveStats.REBUILD_STATIC
   };

   private static int lastPlanTick = Integer.MIN_VALUE;
   private static boolean hotbarFpPovHide;
   private static boolean staticFpPovHide;

   // Third-party layer cadence (ThirdPartyCadence): once per HUD tick, per frame while a probe saw its content move between ticks.
   static final ThirdPartyCadence TP_CADENCE = new ThirdPartyCadence();
   // the last flushCapturedLayer's content was volatile (hash can't tell change from no change)
   private static boolean lastCaptureVolatile;
   private static long cadenceLogs;

   static boolean adaptiveThirdPartyOn() {
      return HudWaveStats.adaptiveThirdParty && HudWaveStats.contentHash;
   }

   // logs every cadence transition (bounded by the probe interval / quiet window: about one a second at most)
   private static void noteCadence(int before, int hudTick) {
      ThirdPartyCadence c = TP_CADENCE;
      if (c.mode() == before) {
         return;
      }
      cadenceLogs++;
      if (c.mode() == ThirdPartyCadence.MODE_FRAME) {
         Aeterna.LOG.info(
            "[HUD][TP_CADENCE] mode=frame reason=probeChanged tick={} probes={} probeChanged={} enters={} attachedSleep={}",
            hudTick, c.probeCaptures, c.probeChanged, c.enters, HudRegistryScan.attached(HudRegistryScan.SLEEP)
         );
      } else {
         Aeterna.LOG.info(
            "[HUD][TP_CADENCE] mode=tick reason={} tick={} frameTicks={} frameCaptures={} intraTickChanges={} exits={}",
            c.lastExitReason >= 0 ? ThirdPartyCadence.EXIT_NAMES[c.lastExitReason] : "-", hudTick, c.frameModeTicks, c.frameCaptures,
            c.intraTickChanges, c.exitsTotal()
         );
      }
   }

   private static final long[] CADENCE_PREV = new long[6];
   private static final long[] CADENCE_RATE = new long[6];
   private static long cadenceWinNs;

   // 1 Hz HUD Engine HUD part (called from churnLine)
   private static void appendCadence(StringBuilder sb) {
      ThirdPartyCadence c = TP_CADENCE;
      long now = System.nanoTime();
      long[] v = {c.tickCaptures, c.probeCaptures, c.probeChanged, c.frameCaptures, c.intraTickChanges, c.enters + c.exitsTotal()};
      double sec = cadenceWinNs == 0L ? 1.0 : Math.max(1e-3, (now - cadenceWinNs) / 1e9);
      cadenceWinNs = now;
      for (int i = 0; i < v.length; i++) {
         CADENCE_RATE[i] = Math.round((v[i] - CADENCE_PREV[i]) / sec);
         CADENCE_PREV[i] = v[i];
      }
      sb.append(" | modHud ").append(!adaptiveThirdPartyOn() ? "TICK(off)" : c.mode() == ThirdPartyCadence.MODE_FRAME ? "FRAME" : "tick")
         .append(" cap/s tick ").append(CADENCE_RATE[0]).append(" probe ").append(CADENCE_RATE[1]).append('(').append(CADENCE_RATE[2]).append(" chg)")
         .append(" frame ").append(CADENCE_RATE[3]).append(" intra ").append(CADENCE_RATE[4]).append(" switch ").append(CADENCE_RATE[5])
         .append(" | tot in ").append(c.enters).append(" out q/v/off/idle ")
         .append(c.exits[ThirdPartyCadence.EXIT_QUIET]).append('/').append(c.exits[ThirdPartyCadence.EXIT_VOLATILE]).append('/')
         .append(c.exits[ThirdPartyCadence.EXIT_OFF]).append('/').append(c.exits[ThirdPartyCadence.EXIT_IDLE])
         .append(" | slow rebuilds ").append(HudWaveStats.C[HudWaveStats.SLOW_REBUILDS]);
   }

   // prof hudWave "thirdPartyCadence" (session totals; the counters are monotonic since launch)
   public static String cadenceJson() {
      ThirdPartyCadence c = TP_CADENCE;
      StringBuilder sb = new StringBuilder(256).append("{\"adaptive\": ").append(adaptiveThirdPartyOn())
         .append(", \"mode\": \"").append(c.mode() == ThirdPartyCadence.MODE_FRAME ? "frame" : "tick").append('"')
         .append(", \"tickCaptures\": ").append(c.tickCaptures).append(", \"probeCaptures\": ").append(c.probeCaptures)
         .append(", \"probeChanged\": ").append(c.probeChanged).append(", \"frameCaptures\": ").append(c.frameCaptures)
         .append(", \"intraTickChanges\": ").append(c.intraTickChanges).append(", \"enters\": ").append(c.enters)
         .append(", \"frameModeTicks\": ").append(c.frameModeTicks).append(", \"exits\": {");
      for (int i = 0; i < ThirdPartyCadence.EXIT_NAMES.length; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(ThirdPartyCadence.EXIT_NAMES[i]).append("\": ").append(c.exits[i]);
      }
      return sb.append("}, \"transitionLogs\": ").append(cadenceLogs).append('}').toString();
   }

   // Third-party layer has nothing to capture: derived from Fabric's registry (no non-vanilla element under SLEEP besides
   // our own Engineer HUD element) and the vanilla sleep fade being off.
   public static boolean thirdPartyIdle(boolean sleeping) {
      return HudWaveStats.skipIdleThirdParty
         && !sleeping
         && !HudRegistryScan.unavailable()
         && HudRegistryScan.attached(HudRegistryScan.SLEEP) == 0;
   }

   // Composites the drawn layers in `mask` (schedule indices, z-order). True when the composite target now holds them.
   private static boolean rebuildComposite(Minecraft mc, int width, int height, int mask) {
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc);
      try {
         boolean any = false;
         compositeTilesValid = GuiTileMask.enabled;
         if (compositeTilesValid) {
            int len = GuiTileMask.length();
            if (compositeTiles.length < len) {
               compositeTiles = new long[len];
            } else {
               GuiTileMask.clear(compositeTiles, len);
            }
         }
         for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
            if ((mask & (1 << i)) != 0) {
               boolean queued = queueCompositeBlit(SCHEDULE_ORDER[i], graphics, any);
               if (queued && compositeTilesValid) {
                  compositeTilesValid = orTiles(SCHEDULE_ORDER[i], compositeTiles);
               }
               any |= queued;
            }
         }
         if (!any) {
            ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
            CAPTURE_STATE.reset();
            COMPOSITE_LAYER.hasContent = true;
            COMPOSITE_LAYER.hasDrawnContent = false;
            return true;
         }
         return flushCapturedLayer(COMPOSITE_LAYER, graphics, gr, width, height) != CAPTURE_FAILED;
      } catch (Throwable t) {
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
         COMPOSITE_LAYER.hasContent = false;
         COMPOSITE_LAYER.hasDrawnContent = false;
         Aeterna.LOG.warn("[HUD][COMPOSITE_FAILED] mask={}", mask, t);
         return false;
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
      if (tight && layer.hasTiles && GuiTileMask.enabled) {
         enqueueTiledBlit(layer, graphics, colorView, guiW, guiH);
         return;
      }
      if (tight) {
         long a = (long)(layer.bx1 - layer.bx0) * (layer.by1 - layer.by0);
         GuiTileMask.bboxPixelsDrawn += a;
         GuiTileMask.tilePixelsDrawn += a;
         GuiTileMask.layerBlitsBbox++;
      }
      if (HudWaveStats.zeroAllocFrame
         && !layer.blitTiled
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
      layer.blitTiled = false;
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

   // Composite capture's tile mask: OR of its member layers' masks (the member blit rects themselves would be re-padded by
   // one GUI unit each and grow the composite by a tile ring per level). Invalid as soon as one member has no tiles.
   private static long[] compositeTiles = new long[0];
   private static boolean compositeTilesValid;

   private static boolean orTiles(HudLayerTarget src, long[] into) {
      if (!src.hasTightBounds || !src.hasTiles || src.tiles == null || src.tileSize != GuiTileMask.tile || src.tileCols != GuiTileMask.cols
         || src.tileRows != GuiTileMask.rows || src.tileWords != GuiTileMask.words) {
         return false;
      }
      int len = GuiTileMask.length();
      for (int i = 0; i < len; i++) {
         into[i] |= src.tiles[i];
      }
      return true;
   }

   // Capture commit: copy the capture's tile occupancy into the layer (composite: the OR of its members).
   private static void commitTiles(HudLayerTarget layer, GuiRenderStateFlag stateFlag) {
      long[] src;
      if (layer == COMPOSITE_LAYER) {
         src = compositeTilesValid ? compositeTiles : null;
         compositeTilesValid = false;
      } else {
         src = stateFlag.aeterna$tileMask();
      }
      if (!GuiTileMask.enabled || !layer.hasTightBounds || src == null) {
         layer.hasTiles = false;
         return;
      }
      int len = stateFlag.aeterna$tileRows() * stateFlag.aeterna$tileWords();
      if (layer.tiles == null || layer.tiles.length < len) {
         layer.tiles = new long[len];
      }
      System.arraycopy(src, 0, layer.tiles, 0, len);
      layer.tileSize = stateFlag.aeterna$tileSize();
      layer.tileCols = stateFlag.aeterna$tileCols();
      layer.tileRows = stateFlag.aeterna$tileRows();
      layer.tileWords = stateFlag.aeterna$tileWords();
      layer.hasTiles = true;
      layer.tileVersion++;
      GuiTileMask.maskRebuilds++;
   }

   private static int[] tileRunsOut = new int[0];
   private static int[] tileRunsOpen = new int[0];

   // One blit element per merged tile-run rect, all sharing one TextureSetup (GuiRenderer batches them into one draw).
   // Rebuilt only when the layer's tiles, target view or GUI size change; reused (zero-alloc) otherwise.
   private static void enqueueTiledBlit(HudLayerTarget layer, GuiGraphicsExtractor graphics, GpuTextureView colorView, int guiW, int guiH) {
      if (!(layer.blitTiled
         && layer.blitView == colorView
         && layer.blitGuiW == guiW
         && layer.blitGuiH == guiH
         && layer.blitTileVersion == layer.tileVersion)) {
         layer.blitTiled = true;
         layer.blitView = colorView;
         layer.blitGuiW = guiW;
         layer.blitGuiH = guiH;
         layer.blitTileVersion = layer.tileVersion;
         layer.blitState = null;
         int cap = 4 * GuiTileMask.maxRects(layer.tileCols, layer.tileRows);
         if (tileRunsOut.length < cap) {
            tileRunsOut = new int[cap];
         }
         if (tileRunsOpen.length < layer.tileCols + 2) {
            tileRunsOpen = new int[layer.tileCols + 2];
         }
         int n = GuiTileMask.runs(layer.tiles, layer.tileCols, layer.tileRows, layer.tileWords, tileRunsOut, tileRunsOpen);
         if (layer.blitRects == null || layer.blitRects.length < n) {
            layer.blitRects = new BlitRenderState[Math.max(n, 4)];
         }
         TextureSetup tex = TextureSetup.singleTexture(colorView, RenderSystem.getSamplerCache().getClampToEdge(FilterMode.NEAREST));
         int ts = layer.tileSize;
         int count = 0;
         long area = 0L;
         for (int k = 0; k < n; k++) {
            int o = k * 4;
            // clip to the layer's padded bbox: tiles never widen what the old blit drew
            int x0 = Math.max(layer.bx0, tileRunsOut[o] * ts);
            int y0 = Math.max(layer.by0, tileRunsOut[o + 1] * ts);
            int x1 = Math.min(layer.bx1, (tileRunsOut[o + 2] + 1) * ts);
            int y1 = Math.min(layer.by1, (tileRunsOut[o + 3] + 1) * ts);
            if (x0 >= x1 || y0 >= y1) {
               continue;
            }
            area += (long)(x1 - x0) * (y1 - y0);
            layer.blitRects[count++] = new BlitRenderState(
               RenderPipelines.GUI_TEXTURED_PREMULTIPLIED_ALPHA,
               tex,
               IDENTITY_POSE,
               x0,
               y0,
               x1,
               y1,
               (float)x0 / (float)guiW,
               (float)x1 / (float)guiW,
               1.0F - (float)y0 / (float)guiH,
               1.0F - (float)y1 / (float)guiH,
               -1,
               null
            );
         }
         for (int k = count; k < layer.blitRects.length; k++) {
            layer.blitRects[k] = null;
         }
         layer.blitRectCount = count;
         layer.blitTileArea = area;
         layer.blitBboxArea = (long)(layer.bx1 - layer.bx0) * (layer.by1 - layer.by0);
         HudWaveStats.inc(HudWaveStats.BLIT_STATE_REBUILDS);
      } else {
         HudWaveStats.inc(HudWaveStats.BLIT_STATE_REUSES);
      }
      for (int k = 0; k < layer.blitRectCount; k++) {
         graphics.guiRenderState.addGuiElement(layer.blitRects[k]);
      }
      GuiTileMask.tilePixelsDrawn += layer.blitTileArea;
      GuiTileMask.bboxPixelsDrawn += layer.blitBboxArea;
      GuiTileMask.rectsDrawn += layer.blitRectCount;
      GuiTileMask.layerBlitsTiled++;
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
      blitScheduled(2, graphics);
   }

   public static void blitEngineerSlowLayer(GuiGraphicsExtractor graphics) {
      blitScheduled(3, graphics);
   }

   // public layer id -> schedule index (z-order position in SCHEDULE_ORDER)
   static int scheduleIndexOf(int layerId) {
      return switch (layerId) {
         case LAYER_HOTBAR_BARS -> 0;
         case LAYER_THIRD_PARTY_MOD_HUDS -> 1;
         case LAYER_ENGINEER_HUDS -> 4;
         default -> 5;
      };
   }

   public static void blitLayer(int layerId, GuiGraphicsExtractor graphics) {
      blitScheduled(scheduleIndexOf(layerId), graphics);
      if (layerId == LAYER_ENGINEER_HUDS) {
         com.engineerclient.hud.EngineerHudCache.renderLiveMapPlayers(graphics);
      }
   }

   // Composite members draw nothing in their own slot except the first, which blits the composite; everything else
   // (layers outside the composite run, excluded high-churn layers) blits its own target with tight bounds.
   private static void blitScheduled(int idx, GuiGraphicsExtractor graphics) {
      if (compositeActiveThisFrame && (compositeMask & (1 << idx)) != 0) {
         if (idx == compositeFirst) {
            blitTarget(COMPOSITE_LAYER, graphics);
         }
         return;
      }
      blitTarget(SCHEDULE_ORDER[idx], graphics);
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
   private static boolean willBlitScheduled(int idx) {
      if (!HudWaveStats.zeroAllocFrame) {
         return true;
      }
      if (compositeActiveThisFrame && (compositeMask & (1 << idx)) != 0) {
         return idx == compositeFirst && hasBlittable(COMPOSITE_LAYER);
      }
      return hasBlittable(SCHEDULE_ORDER[idx]);
   }

   public static boolean willBlitLayer(int layerId) {
      return willBlitScheduled(scheduleIndexOf(layerId));
   }

   public static boolean willBlitEngineerStatic() {
      return willBlitScheduled(2);
   }

   public static boolean willBlitEngineerSlow() {
      return willBlitScheduled(3);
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
      // tile grid of this capture (GuiTileMask): GUI size + Tunables.hudBlitTilePx at the current GUI scale, fixed at reset
      GuiTileMask.configure(
         mc.getWindow().getGuiScaledWidth(),
         mc.getWindow().getGuiScaledHeight(),
         GuiTileMask.tileFor(io.github.aeterna.Tunables.hudBlitTilePx, mc.getWindow().getGuiScale())
      );
      CAPTURE_STATE.reset();
      // every capture is content-hashed while it is extracted (switched off again before its flush renders)
      ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(true);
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

   private static int captureLayer(int layerId, Hud hud, DeltaTracker delta, Minecraft mc, int width, int height) {
      HudLayerTarget layer = LAYERS[layerId];
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc);
      capturingLayer = layerId;
      try {
         hud.extractRenderState(graphics, delta);
         return flushCapturedLayer(layer, graphics, gr, width, height);
      } catch (Throwable t) {
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
         Aeterna.LOG.warn("RetainedHudCache layer {} capture failed; falling back to live HUD", layerId, t);
         layer.hasContent = false;
         layer.hasDrawnContent = false;
         activeThisFrame = false;
         return CAPTURE_FAILED;
      } finally {
         capturingLayer = LAYER_NONE;
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   private static int captureEngineerLayer(HudLayerTarget layer, int tier, DeltaTracker delta, Minecraft mc, int width, int height) {
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc);
      capturingLayer = LAYER_ENGINEER_HUDS;
      try {
         long t0 = System.nanoTime();
         com.engineerclient.hud.EngineerHudCache.beginEngineerCapture(tier == com.engineerclient.hud.EngineerHudCache.TIER_STATIC);
         com.adm.features.ModuleManager.INSTANCE.renderForCache(graphics, delta, tier);
         long tExtract = System.nanoTime();
         int result = flushCapturedLayer(layer, graphics, gr, width, height);
         long tFlush = System.nanoTime();
         long totalNs = tFlush - t0;
         // threshold guessed (Tunables.hudSlowRebuildNs, Render Engine > Tuning, HUD Engine HUD "Tun" line)
         if (totalNs > io.github.aeterna.Tunables.hudSlowRebuildNs) {
            HudWaveStats.inc(HudWaveStats.SLOW_REBUILDS);
            Aeterna.LOG.warn(
               "[HUD][SLOW_REBUILD] layer={} totalMs={} thresholdMs={} extractMs={} flushMs={} result={} topWidget={} widgetMs={}",
               layer.name,
               String.format(java.util.Locale.ROOT, "%.2f", totalNs / 1_000_000.0),
               String.format(java.util.Locale.ROOT, "%.2f", io.github.aeterna.Tunables.hudSlowRebuildNs / 1_000_000.0),
               String.format(java.util.Locale.ROOT, "%.2f", (tExtract - t0) / 1_000_000.0),
               String.format(java.util.Locale.ROOT, "%.2f", (tFlush - tExtract) / 1_000_000.0),
               result == CAPTURE_CHANGED ? "flushed" : "unchanged",
               com.adm.clickgui.HudLayer.INSTANCE.getLastSlowestWidget(),
               String.format(java.util.Locale.ROOT, "%.2f", com.adm.clickgui.HudLayer.INSTANCE.getLastSlowestWidgetNs() / 1_000_000.0)
            );
         }
         return result;
      } catch (Throwable t) {
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
         Aeterna.LOG.warn("RetainedHudCache Engineer layer capture failed; falling back to live HUD", t);
         layer.hasContent = false;
         layer.hasDrawnContent = false;
         activeThisFrame = false;
         return CAPTURE_FAILED;
      } finally {
         capturingLayer = LAYER_NONE;
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   private static boolean unhookedAddLogged;
   public static long unhookedAddCaptures;

   // Pure decision (pinned by HudContentHashTest): may a capture skip its flush because the target already holds exactly
   // these pixels? submitted=false is the empty case (target keeps nothing drawn).
   static boolean captureUnchanged(
      boolean enabled, boolean hasContent, boolean hasDrawnContent, boolean targetAlive, boolean submitted, boolean volatileContent,
      boolean hashValid, long previousHash, long hash, boolean depthMatches
   ) {
      if (!enabled || !hasContent) {
         return false;
      }
      if (!submitted) {
         return !hasDrawnContent;
      }
      return hasDrawnContent && targetAlive && !volatileContent && hashValid && previousHash == hash && depthMatches;
   }

   // Flushes the extracted capture into the layer's target unless its content hash says the target already holds it.
   // Targets carry no depth buffer (no vanilla GUI pipeline has a depth state; GuiRenderer.executeDrawRange handles
   // !hasDepth) unless a captured element's pipeline wants one or the capture requested blur (GuiRenderer clears the
   // target's depth there): then that layer gets a D32 target and the transition is logged.
   private static int flushCapturedLayer(
      HudLayerTarget layer, GuiGraphicsExtractor graphics, GameRendererHudAccessor gr, int width, int height
   ) {
      GuiRenderStateFlag stateFlag = (GuiRenderStateFlag)graphics.guiRenderState;
      GuiContentHasher hasher = stateFlag.aeterna$contentHasher();
      // the hash covers extraction only: glyphs/blits GuiRenderer adds while preparing are derived from it
      stateFlag.aeterna$setContentHashing(false);
      boolean submitted = stateFlag.aeterna$hasSubmittedElements();
      long hash = hasher != null ? hasher.hash() : 0L;
      int unhooked = stateFlag.aeterna$unhookedAdds();
      if (unhooked > 0) {
         unhookedAddCaptures++;
         if (!unhookedAddLogged) {
            unhookedAddLogged = true;
            Aeterna.LOG.error(
               "[HUD][TRIPWIRE] layer={} unhookedAdds={}: an add* on GuiRenderState skipped findAppropriateNode (another mod reroutes it);"
                  + " captures are treated as changed every time (no content-hash skip) until this is fixed",
               layer.name, unhooked
            );
         }
      }
      boolean volatileContent = hasher == null || hasher.isVolatile() || unhooked > 0;
      lastCaptureVolatile = submitted && volatileContent;
      boolean blur = stateFlag.aeterna$blurRequested();
      boolean wantsDepth = !HudWaveStats.noDepthTargets || blur || hasher != null && hasher.depthPipelines() > 0;
      if (submitted) {
         layer.compared++;
         HudWaveStats.inc(HudWaveStats.CONTENT_COMPARED);
      }
      if (captureUnchanged(
         HudWaveStats.contentHash, layer.hasContent, layer.hasDrawnContent, layer.target != null, submitted, volatileContent,
         layer.contentHashValid, layer.contentHash, hash, wantsDepth == layer.targetHasDepth
      )) {
         CAPTURE_STATE.reset();
         if (submitted) {
            layer.unchanged++;
            HudWaveStats.inc(HudWaveStats.CONTENT_UNCHANGED);
         } else {
            layer.emptySkips++;
            HudWaveStats.inc(HudWaveStats.CONTENT_EMPTY_SKIPS);
         }
         return CAPTURE_UNCHANGED;
      }
      layer.changed++;
      HudWaveStats.inc(HudWaveStats.CONTENT_CHANGED);
      if (!submitted) {
         layer.hasContent = true;
         layer.hasDrawnContent = false;
         layer.hasTightBounds = false;
         layer.hasTiles = false;
         layer.contentHashValid = false;
         return CAPTURE_CHANGED;
      }
      if (volatileContent) {
         layer.volatileFlushes++;
         HudWaveStats.inc(HudWaveStats.CONTENT_VOLATILE);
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
      commitTiles(layer, stateFlag);
      TextureTarget target = layer.target;
      if (target == null || target.width != width || target.height != height || layer.targetHasDepth != wantsDepth) {
         if (target != null) {
            target.destroyBuffers();
         }
         if (wantsDepth && HudWaveStats.noDepthTargets && !layer.targetHasDepth) {
            com.mojang.renderpearl.api.pipeline.RenderPipeline p = hasher != null ? hasher.firstDepthPipeline() : null;
            Aeterna.LOG.warn(
               "[HUD][DEPTH_TARGET] layer={} pipeline={} depthElements={} blur={} -> this layer's target gets a D32 depth buffer",
               layer.name, p != null ? p.getLocation() : "-", hasher != null ? hasher.depthPipelines() : -1, blur
            );
         } else if (!wantsDepth && layer.targetHasDepth) {
            Aeterna.LOG.info("[HUD][DEPTH_TARGET] layer={} depth no longer needed -> colour-only target", layer.name);
         }
         target = new TextureTarget(layer.name, width, height, GpuFormat.RGBA8_UNORM, wantsDepth ? GpuFormat.D32_FLOAT : null);
         layer.target = target;
         layer.targetHasDepth = wantsDepth;
         layer.allocs++;
         HudWaveStats.inc(HudWaveStats.TARGET_ALLOCS);
      }

      if (wantsDepth) {
         layer.depthFlushes++;
         HudWaveStats.inc(HudWaveStats.DEPTH_TARGET_FLUSHES);
         RenderSystem.getDevice()
            .createCommandEncoder()
            .clearColorAndDepthTextures(target.getColorTexture(), CLEAR_ZERO, target.getDepthTexture(), 1.0);
      } else {
         RenderSystem.getDevice().createCommandEncoder().clearColorTexture(target.getColorTexture(), CLEAR_ZERO);
      }

      gr.aeterna$setMainRenderTarget(target);
      flushing = true;
      captureRenderer(Minecraft.getInstance()).render();
      layer.hasContent = true;
      layer.hasDrawnContent = true;
      layer.contentHash = hash;
      layer.contentHashValid = !volatileContent;
      layer.rebuildCount++;
      return CAPTURE_CHANGED;
   }

   private static int bypassReason(Minecraft mc, Hud hud) {
      if (!Aeterna.enabled) {
         return BYPASS_ENGINE_OFF;
      }
      if (!Aeterna.retainedHud) {
         return BYPASS_HUD_CACHING_OFF;
      }
      if (ModCompat.HAS_GNETUM) {
         return BYPASS_GNETUM;
      }
      if (StateVerifier.active) {
         return BYPASS_STATE_VERIFIER;
      }
      if (mc.level == null || mc.player == null) {
         return BYPASS_NO_WORLD;
      }
      if (hud.isHidden()) {
         return BYPASS_HUD_HIDDEN;
      }
      if (mc.gui.screen() instanceof LevelLoadingScreen) {
         return BYPASS_LOADING_SCREEN;
      }
      return HudEditor.isOpen() ? BYPASS_HUD_EDITOR : BYPASS_NONE;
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

   private static long computeHotbarBarsFingerprint(Minecraft mc, LocalPlayer player, HudStateAccessor hudAcc, int hudTick, DeltaTracker delta) {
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
      t[HudWaveStats.HT_ATTACHED] = probeAttachedTerm(HudRegistryScan.HOTBAR_LAYER_ROOTS, mc, delta, hudTick);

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

   // ---- Third-party elements attached to roots drawn inside the hotbar / static captures ----
   // Fabric's HudMixin draws them around their vanilla element, so they end up inside that layer's capture, whose key knows
   // nothing about them. Once per HUD tick (the third-party cadence) they alone are extracted into the capture state and
   // content-hashed (no GPU work); that hash is the layer's "attached" term, so the layer recaptures (in vanilla draw order)
   // exactly when their output changes. Volatile output (identity-hashed / PiP / obfuscated) changes the term every tick.
   private static boolean probeFailureLogged;

   static long probeAttachedTerm(int[] roots, Minecraft mc, DeltaTracker delta, int hudTick) {
      if (!HudWaveStats.attachedProbe) {
         return 0L;
      }
      if (HudRegistryScan.unavailable()) {
         // registry internals unknown: assume attachments change every tick (third-party cadence)
         return hudTick;
      }
      if (HudRegistryScan.attachedSum(roots) == 0) {
         return 0L;
      }
      GuiGraphicsExtractor graphics = beginCapture(mc, false);
      int saved = capturingLayer;
      capturingLayer = LAYER_PROBE;
      try {
         int ran = HudRegistryScan.extractAttachedProbe(roots, graphics, delta);
         HudWaveStats.inc(HudWaveStats.ATTACH_PROBES);
         HudWaveStats.add(HudWaveStats.ATTACH_PROBE_ELEMENTS, ran);
         GuiContentHasher hasher = ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$contentHasher();
         if (hasher == null) {
            return hudTick;
         }
         long h = hasher.hash();
         if (hasher.isVolatile()) {
            h = GuiContentHasher.mix(h, hudTick);
         }
         return h == 0L ? 1L : h;
      } catch (Throwable t) {
         if (!probeFailureLogged) {
            probeFailureLogged = true;
            Aeterna.LOG.warn("[HUD][ATTACH_PROBE_FAILED] roots={} falling back to per-tick recapture", roots.length, t);
         }
         return hudTick;
      } finally {
         capturingLayer = saved;
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
      }
   }

   // ---- Static packets layer fingerprint (per-term) ----
   private static long computeStaticPacketsFingerprint(
      Minecraft mc, LocalPlayer player, Hud hud, HudStateAccessor hudAcc, int hudTick, DeltaTracker delta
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
      t[HudWaveStats.ST_ATTACHED] = probeAttachedTerm(HudRegistryScan.STATIC_LAYER_ROOTS, mc, delta, hudTick);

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
         return flushCapturedLayer(TAB_LAYER, graphics, gr, cachedWidth, cachedHeight) != CAPTURE_FAILED;
      } catch (Throwable t) {
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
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
