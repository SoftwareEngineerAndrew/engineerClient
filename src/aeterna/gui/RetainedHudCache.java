package io.github.aeterna.gui;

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
import net.fabricmc.fabric.impl.client.rendering.GuiRendererExtensions;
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

// Offscreen TextureTarget layers, each recaptured in the frame its per-frame key changes (every dirty layer in the same
// frame, in z order): HOTBAR_BARS (hotbar, bars, item name, effects, boss bar), THIRD_PARTY_MOD_HUDS (SLEEP slot: extracted
// every frame while anything is attached, flushed on content change), ENGINEER_HUDS (three tiers, EngineerHudCache keys;
// Dungeon Map markers live), STATIC_PACKETS (demo, scoreboard, action bar, titles, chat). Crosshair, camera overlays,
// subtitles: live. Tab list: own target, drawn live above the composite.
public final class RetainedHudCache {
   public static final int LAYER_NONE = -1;
   public static final int LAYER_HOTBAR_BARS = 0;
   public static final int LAYER_THIRD_PARTY_MOD_HUDS = 1;
   public static final int LAYER_ENGINEER_HUDS = 2;
   public static final int LAYER_STATIC_PACKETS = 3;
   public static final int LAYER_COUNT = 4;

   // GUI ring slots (rotated once per frame by GuiRenderer.endFrame; renders within a frame share a slot and grow it) x
   // frames in flight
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
   // the 6 retained layers in z order (capture order, composite runs)
   private static final HudLayerTarget[] SCHEDULE_ORDER = {
      LAYERS[LAYER_HOTBAR_BARS], LAYERS[LAYER_THIRD_PARTY_MOD_HUDS], ENGINEER_STATIC_LAYER, ENGINEER_SLOW_LAYER, LAYERS[LAYER_ENGINEER_HUDS], LAYERS[LAYER_STATIC_PACKETS]
   };
   private static final boolean[] SCHEDULE_DIRTY = new boolean[SCHEDULE_ORDER.length];
   private static final long[] SCHEDULE_FP = new long[SCHEDULE_ORDER.length];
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
   // tick of the last vanilla key evaluation (Per-Frame Keys off: once per tick)
   private static int lastKeyTick = Integer.MIN_VALUE;
   private static boolean lastKeyPovHide;
   // epoch of the last full vanilla key computation (HudWaveStats.epochKeys)
   private static int lastKeyPackets;
   private static int lastKeySettings;
   private static int lastKeyInput;
   private static int lastKeyGuiW;
   private static int lastKeyGuiH;
   private static @Nullable Object lastKeyPlayer;
   private static final long[] SHADOW_KEYS = new long[HudUnits.UNIT_COUNT];
   private static int epochMismatchLogs;
   private static final long[] UNIT_KEYS = new long[HudUnits.UNIT_COUNT];
   private static long hotbarFp;
   private static long staticFp;
   private static long hotbarAttachedTerm;
   private static long staticAttachedTerm;
   // key inputs outside HudKeys.T at the keyed layers' last capture ([0] hotbar, [1] static): first-cause attribution only
   private static final long[] ATTACHED_AT_CAPTURE = new long[2];
   // Q17: each vanilla unit's key at its layer's last capture (moved units = partial redraw candidates)
   private static final long[] UNIT_KEYS_AT_CAPTURE = new long[HudUnits.UNIT_COUNT];
   // set by the schedule loop for the next captureLayer call: the layer is dirty only because unit keys moved
   private static boolean partialAllowed;
   private static long[] clearRegion = new long[0];
   private static int[] clearRuns = new int[0];
   private static int[] clearOpen = new int[0];
   private static final int PARTIAL_FALLBACK = -100;
   private static final boolean[] POV_AT_CAPTURE = new boolean[2];

   private static final class HudLayerTarget {
      final String name;
      @Nullable TextureTarget target;
      boolean hasContent;
      boolean hasDrawnContent;
      // content kept but known out of date (world swap, GUI scale, resource reload): recaptured and flushed unconditionally
      boolean stale;
      // bumped whenever the target's pixels change; the composite records its members' versions
      int version;
      // last capture was volatile (pixels move without any key change)
      boolean lastVolatile;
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
      int blitScale = -1;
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
         this.stale = true;
         this.contentHashValid = false;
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
         this.lastVolatile = false;
         this.version++;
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

   // Per-layer capture outcomes; profiler resets at session start.
   public static String schedulerJson() {
      StringBuilder sb = new StringBuilder(512).append('{');
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         HudLayerTarget t = SCHEDULE_ORDER[i];
         if (i > 0) {
            sb.append(", ");
         }
         sb.append(String.format(
            java.util.Locale.ROOT,
            "\"%s\": {\"rebuilds\": %d, \"compared\": %d, \"unchanged\": %d, \"emptySkips\": %d, \"changed\": %d, \"volatileFlushes\": %d,"
               + " \"depthFlushes\": %d, \"churnPerSec\": %d, \"excluded\": %b, \"bytes\": %d, \"depth\": %b, \"allocs\": %d}",
            t.name.substring(t.name.indexOf(':') + 1),
            t.rebuildCount,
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
      // targets only: the capture renderer outlives persistent bypasses (P62); counting it re-freed every bypassed frame
      return false;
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
      sb.append(" (limit ").append(io.github.aeterna.Tunables.hudCompositeChurnLimit).append("/s rejoin<=")
         .append(io.github.aeterna.Tunables.hudCompositeChurnRejoin).append("/s, direct<=")
         .append(io.github.aeterna.Tunables.hudDirectBlitMaxLayers).append(" layers, * = outside composite) | comp mask ");
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         sb.append((compositeMask & (1 << i)) != 0 ? SHORT[i].charAt(0) : '-');
      }
      sb.append(" | us/frame keys ");
      appendCost(sb, HudWaveStats.FC_KEYS);
      sb.append(" probes+tp ");
      appendCost(sb, HudWaveStats.FC_CONTENT_KEYED);
      sb.append(" eng ");
      appendCost(sb, HudWaveStats.FC_ENGINEER_KEYS);
      sb.append(" cap ");
      appendCost(sb, HudWaveStats.FC_CAPTURES);
      sb.append(" | live slots ").append(Integer.bitCount(HotbarLiveSlots.liveMask())).append(' ');
      appendCost(sb, HudWaveStats.FC_LIVE_SLOTS);
      sb.append(" conflicts/s ").append(HudWaveStats.WIN_RATE[HudWaveStats.LIVE_SLOT_CONFLICTS] + HudWaveStats.WIN_RATE[HudWaveStats.LIVE_SLOT_EXCEEDS]);
      sb.append(" | pass ");
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         sb.append(PASS[i] ? SHORT[i].charAt(0) : '-');
      }
      sb.append(' ');
      appendCost(sb, HudWaveStats.FC_PASS_THROUGH);
      return sb.toString();
   }

   private static void appendCost(StringBuilder sb, int part) {
      sb.append(String.format(java.util.Locale.ROOT, "%.1f/%.0f", HudWaveStats.FC_WIN_AVG_US[part], HudWaveStats.FC_WIN_MAX_US[part]));
   }

   // The capture being extracted read inconsistent state (a map packet changed rooms mid-draw): it is thrown away, this frame
   // draws the HUD live, and the layer is recaptured next frame.
   public static void discardCapture() {
      if (capturingLayer >= 0) {
         captureDiscarded = true;
      }
   }

   private static boolean captureDiscarded;

   // World swap, resource reload: every layer keeps its pixels until recaptured (all of them in the next active frame) and
   // drops its content hash, so the recapture always flushes.
   public static void invalidateAll() {
      for (HudLayerTarget t : ALL_TARGETS) {
         t.invalidate();
      }
      HudUnitRegions.invalidateAll();
      HudKeys.clearWorldRefs();
      tabFpObjective = null;
      tabFpSkinEpoch = Integer.MIN_VALUE;
   }

   /** Everything: targets and the capture renderer (resource reload / cache clears). */
   public static void destroy() {
      freeTargets();
      if (captureRenderer != null) {
         captureRenderer.close();
         captureRenderer = null;
         HudWaveStats.inc(HudWaveStats.CAPTURE_RENDERER_CLOSES);
      }
   }

   /**
    * P62: the saved HUD images and capture state ("Free HUD Memory When Off" promises these), not the capture renderer: closing it
    * on every persistent bypass made the next enable rebuild it in a frame (2.7-4 ms; its picture-in-picture renderers and Fabric's
    * per-frame pools). The renderer's own lifetime ends at destroy().
    */
   static void freeTargets() {
      for (int i = 0; i < LAYER_COUNT; i++) {
         LAYERS[i].destroyTarget();
      }
      ENGINEER_STATIC_LAYER.destroyTarget();
      ENGINEER_SLOW_LAYER.destroyTarget();
      COMPOSITE_LAYER.destroyTarget();
      TAB_LAYER.destroyTarget();
      ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
      CAPTURE_STATE.reset();
      captureGraphics = null;
      HotbarLiveSlots.clear();
      java.util.Arrays.fill(PASS, false);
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
      lastKeyTick = Integer.MIN_VALUE;
      tabFpObjective = null;
      tabFpSkinEpoch = Integer.MIN_VALUE;
      HudUnitRegions.invalidateAll();
      HudKeys.clearWorldRefs();
   }

   // Shadow: the full keys must equal the reused ones; the full ones are kept.
   private static void shadowVanillaKeys(Minecraft mc, LocalPlayer player, Hud hud, HudStateAccessor hudAcc, DeltaTracker delta) {
      HudWaveStats.inc(HudWaveStats.EPOCH_SHADOW_CHECKS);
      System.arraycopy(UNIT_KEYS, 0, SHADOW_KEYS, 0, SHADOW_KEYS.length);
      HudKeys.computeVanillaKeys(mc, player, hud, hudAcc, delta, povHide, UNIT_KEYS);
      for (int u = 0; u < SHADOW_KEYS.length; u++) {
         if (SHADOW_KEYS[u] != UNIT_KEYS[u]) {
            HudWaveStats.inc(HudWaveStats.EPOCH_VANILLA_MISMATCH);
            if (epochMismatchLogs++ < 32) {
               Aeterna.LOG.warn("[HUD][EPOCH_MISMATCH] unit={}", HudUnits.NAMES[u]);
            }
         }
      }
   }

   public static boolean shouldSkipDuringCapture(int activeCaptureLayer, int elementLayer) {
      return activeCaptureLayer != LAYER_NONE && activeCaptureLayer != elementLayer;
   }

   public static boolean shouldRenderEngineerInFabricSlot() {
      return !activeThisFrame;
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
      boolean tracking = !isPersistentBypass(reason);
      if (tracking && !GuiContentHasher.tracking) {
         // texture writes were not versioned while off: no stored content hash can be trusted
         for (HudLayerTarget t : ALL_TARGETS) {
            t.contentHashValid = false;
         }
      }
      GuiContentHasher.tracking = tracking;
      com.engineerclient.hud.EngineerHudCache.syncClock(hud.getGuiTicks(), System.nanoTime());
      if (reason != BYPASS_NONE) {
         // Short bypasses (warps, loading screens, F1, HUD editor) keep every layer's pixels and key: the first active frame
         // recaptures exactly the layers whose key moved, all in that frame. Persistent bypasses (engine off, HUD Caching
         // off, Gnetum) free every target and the capture renderer.
         boolean persistent = HudWaveStats.freeTargetsWhenOff ? isPersistentBypass(reason) : !Aeterna.enabled;
         if (persistent && (anyTargetAllocated() || cachedWidth != -1)) {
            long bytes = retainedBytes();
            freeTargets();
            lastFreedReason = BYPASS_NAMES[reason];
            lastFreedBytes = bytes;
            HudWaveStats.inc(HudWaveStats.TARGETS_FREED);
            if (io.github.aeterna.Tunables.devLogging) {
               Aeterna.LOG.info("[HUD][TARGETS_FREED] reason={} bytes={} captureRendererKept={}", BYPASS_NAMES[reason], bytes, captureRenderer != null);
            }
         }
         activeThisFrame = false;
         compositeActiveThisFrame = false;
         cameraFastPathThisFrame = false;
         java.util.Arrays.fill(PASS, false);
         return;
      }

      Window window = mc.getWindow();
      int width = window.getWidth();
      int height = window.getHeight();
      int guiScale = window.getGuiScale();
      if (width <= 0 || height <= 0) {
         activeThisFrame = false;
         cameraFastPathThisFrame = false;
         return;
      }

      int epoch = RenderStateCache.currentEpoch();
      ClientLevel level = mc.level;
      if (width != cachedWidth || height != cachedHeight || guiScale != cachedGuiScale || epoch != cachedEpoch || level != cachedLevel) {
         // every layer is recaptured this frame (targets are resized by their flush); until then nothing is blank
         invalidateAll();
         cachedWidth = width;
         cachedHeight = height;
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

      boolean firstPerson = mc.options.getCameraType().isFirstPerson();
      if (hudTick != lastPlanTick) {
         lastPlanTick = hudTick;
         lastPlanPackets = HudVersions.packets;
         lastPlanFirstPerson = firstPerson;
         HudRegistryScan.refresh();
         planCameraOverlays(mc, player);
      } else if (firstPerson != lastPlanFirstPerson) {
         lastPlanFirstPerson = firstPerson;
         lastPlanPackets = HudVersions.packets;
         HudWaveStats.inc(HudWaveStats.CAMERA_TYPE_REPLANS);
         planCameraOverlays(mc, player);
      } else if (HudVersions.packets != lastPlanPackets) {
         // armor (carved pumpkin) and frozen ticks (powder snow) arrive in packets: re-plan in that frame, as vanilla's per-frame
         // check would, not at the next HUD tick (latency audit #12)
         lastPlanPackets = HudVersions.packets;
         HudWaveStats.inc(HudWaveStats.CAMERA_PACKET_REPLANS);
         planCameraOverlays(mc, player);
      }
      cameraFastPathThisFrame = cameraFastPathPlanned;

      boolean keysDue = HudWaveStats.perFrameKeys || hudTick != lastKeyTick || povHide != lastKeyPovHide;
      if (keysDue) {
         int packets = HudVersions.packets;
         int settings = HudVersions.settings;
         int input = HudVersions.input;
         int guiW = window.getGuiScaledWidth();
         int guiH = window.getGuiScaledHeight();
         boolean epochMoved = hudTick != lastKeyTick || povHide != lastKeyPovHide || packets != lastKeyPackets || settings != lastKeySettings
            || input != lastKeyInput || guiW != lastKeyGuiW || guiH != lastKeyGuiH || player != lastKeyPlayer || mc.gui.screen() != null
            || HudKeys.fullDue;
         lastKeyTick = hudTick;
         lastKeyPovHide = povHide;
         lastKeyPackets = packets;
         lastKeySettings = settings;
         lastKeyInput = input;
         lastKeyGuiW = guiW;
         lastKeyGuiH = guiH;
         lastKeyPlayer = player;
         if (epochMoved || !HudWaveStats.perFrameKeys || !HudWaveStats.epochKeys) {
            HudKeys.computeVanillaKeys(mc, player, hud, hudAcc, delta, povHide, UNIT_KEYS);
         } else {
            HudWaveStats.inc(HudWaveStats.EPOCH_REUSED_FRAMES);
            HudKeys.refreshFrameKeys(mc, player, hud, hudAcc, delta, povHide, UNIT_KEYS);
            if (HudWaveStats.epochKeysShadow) {
               shadowVanillaKeys(mc, player, hud, hudAcc, delta);
            }
         }
      }
      long tKeys = System.nanoTime();
      if (keysDue) {
         hotbarAttachedTerm = probeAttachedTerm(HudRegistryScan.HOTBAR_LAYER_ROOTS, mc, delta, hudTick);
         staticAttachedTerm = probeAttachedTerm(HudRegistryScan.STATIC_LAYER_ROOTS, mc, delta, hudTick);
      }
      hotbarFp = layerKey(LAYER_HOTBAR_BARS, hotbarAttachedTerm);
      staticFp = layerKey(LAYER_STATIC_PACKETS, staticAttachedTerm);
      long tProbes = System.nanoTime();

      boolean sleeping = player.getSleepTimer() > 0;
      HudLayerTarget tp = LAYERS[LAYER_THIRD_PARTY_MOD_HUDS];
      boolean thirdPartyDirty;
      if (thirdPartyIdle(sleeping)) {
         // Nothing can draw in the third-party slot: no non-vanilla element attached under SLEEP (derived from Fabric's
         // registry) and no vanilla sleep fade. The layer is "captured, empty".
         thirdPartyDirty = false;
         if (!tp.hasContent || tp.hasDrawnContent || tp.stale) {
            tp.hasContent = true;
            tp.hasDrawnContent = false;
            tp.hasTightBounds = false;
            tp.stale = false;
            tp.lastVolatile = false;
            tp.version++;
            tp.lastTick = hudTick;
         }
         HudWaveStats.inc(HudWaveStats.THIRD_PARTY_SKIPS);
      } else {
         // content-keyed: extracted every frame, the content hash decides whether anything is flushed
         thirdPartyDirty = HudWaveStats.contentKeyed || sleeping || hudTick != tp.lastTick;
      }

      long engineerFp = com.engineerclient.hud.EngineerHudCache.computeFingerprint(hudTick, nowNs);
      long tEngineer = System.nanoTime();

      HudLayerTarget[] order = SCHEDULE_ORDER;
      long[] fp = SCHEDULE_FP;
      fp[0] = hotbarFp;
      fp[1] = tp.lastFingerprint;
      fp[2] = com.engineerclient.hud.EngineerHudCache.lastStaticFp();
      fp[3] = com.engineerclient.hud.EngineerHudCache.lastSlowFp();
      fp[4] = engineerFp;
      fp[5] = staticFp;
      boolean[] dirty = SCHEDULE_DIRTY;
      for (int i = 0; i < order.length; i++) {
         HudLayerTarget layer = order[i];
         PASS[i] = HudWaveStats.volatilePassThrough && layer.lastVolatile;
         PASS_SEEN[i] = false;
         PASS_VOLATILE[i] = false;
         if (PASS[i]) {
            dirty[i] = false;
            HudWaveStats.inc(HudWaveStats.PASS_THROUGH_LAYERS);
            continue;
         }
         boolean keyed = i == 1 ? thirdPartyDirty : fp[i] != layer.lastFingerprint;
         boolean volatileDue = HudWaveStats.volatileRecapture && layer.lastVolatile;
         dirty[i] = !layer.hasContent || layer.stale || keyed || volatileDue;
         if (dirty[i] && !keyed && !layer.stale && layer.hasContent) {
            HudWaveStats.inc(HudWaveStats.VOLATILE_RECAPTURES);
         }
      }

      // Every dirty layer is captured in this frame, in z order: no layer ever shows a value later than vanilla would.
      boolean captured = false;
      for (int i = 0; i < order.length; i++) {
         if (!dirty[i]) {
            continue;
         }
         HudLayerTarget layer = order[i];
         boolean firstBuild = !layer.hasContent;
         if (layer.stale) {
            HudWaveStats.inc(HudWaveStats.STALE_RECAPTURES);
         }
         if (i == 0 && hotbarLive || i == 5 && staticLive) {
            HudWaveStats.inc(HudWaveStats.LIVE_KEY_CAPTURES);
         }
         int causeSlot = i == 0 ? 0 : i == 5 ? 1 : -1;
         int cause = -1;
         if (causeSlot >= 0) {
            long attached = causeSlot == 0 ? hotbarAttachedTerm : staticAttachedTerm;
            cause = HudWaveStats.firstCause(causeSlot == 0 ? LAYER_HOTBAR_BARS : LAYER_STATIC_PACKETS, firstBuild, layer.stale,
               fp[i] != layer.lastFingerprint, UNIT_KEYS, HudKeys.T, HudKeys.T_AT_CAPTURE, povHide, POV_AT_CAPTURE[causeSlot], attached,
               ATTACHED_AT_CAPTURE[causeSlot]);
         }
         partialAllowed = causeSlot >= 0 && HudWaveStats.partialUnits && !firstBuild && !layer.stale && fp[i] != layer.lastFingerprint
            && (causeSlot == 0 ? hotbarAttachedTerm : staticAttachedTerm) == ATTACHED_AT_CAPTURE[causeSlot] && povHide == POV_AT_CAPTURE[causeSlot];
         int result = switch (i) {
            case 0 -> captureLayer(LAYER_HOTBAR_BARS, hud, delta, mc, width, height);
            case 1 -> captureLayer(LAYER_THIRD_PARTY_MOD_HUDS, hud, delta, mc, width, height);
            case 2 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_STATIC, delta, mc, width, height);
            case 3 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_SLOW, delta, mc, width, height);
            case 4 -> captureEngineerLayer(layer, com.engineerclient.hud.EngineerHudCache.TIER_FAST, delta, mc, width, height);
            default -> captureLayer(LAYER_STATIC_PACKETS, hud, delta, mc, width, height);
         };
         if (result == CAPTURE_FAILED) {
            // this frame draws the whole HUD live (activeThisFrame is off); the layer is recaptured next frame
            break;
         }
         captured = true;
         if (cause >= 0) {
            HudWaveStats.countFirstCause(causeSlot, cause);
            ATTACHED_AT_CAPTURE[causeSlot] = causeSlot == 0 ? hotbarAttachedTerm : staticAttachedTerm;
            POV_AT_CAPTURE[causeSlot] = povHide;
         }
         layer.stale = false;
         if (i == 0) {
            // Hud.extractPlayerHealth moved displayHealth / lastHealthTime / healthBlinkTime while it was captured
            UNIT_KEYS[HudUnits.U_STATUS] = HudKeys.statusKeyAfterCapture();
            hotbarFp = layerKey(LAYER_HOTBAR_BARS, hotbarAttachedTerm);
            fp[0] = hotbarFp;
         }
         if (causeSlot >= 0) {
            int capturedLayer = causeSlot == 0 ? LAYER_HOTBAR_BARS : LAYER_STATIC_PACKETS;
            for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
               if (HudUnits.LAYER[u] == capturedLayer) {
                  UNIT_KEYS_AT_CAPTURE[u] = UNIT_KEYS[u];
               }
            }
         }
         if (i != 1) {
            layer.lastFingerprint = fp[i];
         }
         layer.lastTick = hudTick;
         layer.lastRebuildNs = nowNs;
         HudWaveStats.inc(REBUILD_COUNTERS[i]);
         if (i == 0 || i == 5) {
            int layerId = i == 0 ? LAYER_HOTBAR_BARS : LAYER_STATIC_PACKETS;
            for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
               if (HudUnits.LAYER[u] == layerId) {
                  HudWaveStats.attributeUnitTerms(u, HudKeys.T, HudKeys.T_AT_CAPTURE, firstBuild);
               }
            }
         }
         if (result == CAPTURE_CHANGED) {
            layer.windowChanges++;
            if (layer.hasDrawnContent) {
               int mask = SCHEDULE_MASKS[i];
               FrameWatch.recordHudRebuild(mask);
               io.github.aeterna.prof.AeternaProfiler.recordHudRebuild(mask);
            }
         }
      }
      rollChurnWindow(nowNs);

      if (activeThisFrame) {
         boolean overlayActive = com.engineerclient.hud.EngineerHudCache.hasActiveOverlay();
         int drawn = 0;
         int excluded = 0;
         // passed-through layers and a hotbar with live slots draw live at their own slot: never inside the composite
         int forced = HotbarLiveSlots.liveMask() != 0 ? 1 : 0;
         for (int i = 0; i < order.length; i++) {
            if (PASS[i]) {
               forced |= 1 << i;
            } else if (hasBlittable(order[i])) {
               drawn |= 1 << i;
            }
            if (order[i].excluded) {
               excluded |= 1 << i;
            }
         }
         // an active full-screen overlay sits between the third-party and Engineer layers: no composite that frame
         int mask = overlayActive ? 0 : planCompositeRun(drawn, (HudWaveStats.splitChurnLayers ? excluded : 0) | forced, order.length);
         boolean rebuilt = false;
         if (mask != 0 && compositeStale(mask)) {
            compositeBuiltMask = rebuildComposite(mc, width, height, mask) ? mask : 0;
            if (compositeBuiltMask != 0) {
               recordCompositeVersions(mask);
            }
            rebuilt = true;
            HudWaveStats.inc(HudWaveStats.REBUILD_COMPOSITE);
         } else if (captured) {
            // captures ran without touching the composite (unchanged content, or the layers are blitted directly)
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
            if (io.github.aeterna.Tunables.devLogging) {
               Aeterna.LOG.info("[HUD][COMPOSITE_PLAN] mask={} drawn={} excluded={} first={}", Integer.toBinaryString(mask), Integer.toBinaryString(drawn),
                  Integer.toBinaryString(excluded), compositeFirst);
            }
         }
      } else {
         compositeActiveThisFrame = false;
         compositeMask = 0;
         compositeFirst = -1;
         cameraFastPathThisFrame = false;
      }
      long tEnd = System.nanoTime();
      HudWaveStats.frameCost(HudWaveStats.FC_KEYS, tKeys - nowNs);
      HudWaveStats.frameCost(HudWaveStats.FC_CONTENT_KEYED, tProbes - tKeys);
      HudWaveStats.frameCost(HudWaveStats.FC_ENGINEER_KEYS, tEngineer - tProbes);
      HudWaveStats.frameCost(HudWaveStats.FC_CAPTURES, tEnd - tEngineer);
      HudWaveStats.frameCostFrame();
      // same timestamps as the frame-cost buckets above (vanilla keys + content probes + engineer keys), not a second timer
      io.github.aeterna.prof.AeternaProfiler.phaseAddNs(io.github.aeterna.prof.ProfPhases.HUD_KEYS, tEngineer - nowNs);
   }

   private static boolean hotbarLive;
   private static boolean staticLive;

   // A layer's key: its units' keys (HudKeys, vanilla draw order) plus its attached-element probe. A LIVE unit makes the key
   // differ every frame (recapture each frame; the content hash still skips unchanged flushes).
   private static long layerKey(int layerId, long attachedTerm) {
      long h = 0xCBF29CE484222325L ^ layerId;
      boolean live = false;
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         if (HudUnits.LAYER[u] != layerId) {
            continue;
         }
         long k = UNIT_KEYS[u];
         if (k == HudKeys.LIVE) {
            live = true;
         }
         h = mixLong(h, k);
      }
      h = mixLong(h, attachedTerm);
      if (layerId == LAYER_HOTBAR_BARS) {
         hotbarLive = live;
      } else {
         staticLive = live;
      }
      return live ? mixLong(h, frameCounter) : h;
   }

   // ---- composite planning ----
   // The composite merges one run of consecutive (z-order) schedule layers into a single target blitted in the slot of
   // the run's first drawn layer. Layers whose content changes often (churnPerSec >= Tunables.hudCompositeChurnLimit) split the runs:
   // they are blitted directly with tight bounds, so their changes never re-composite the stable layers. Only the run with
   // the most drawn layers is composited, and only when that is worth a target (compositePaysOff); with the default
   // threshold (> 2 layers of 6) at most one run can qualify, and only the best run is ever composited, so one composite
   // target is enough at any threshold.
   private static int compositeMask;
   private static int compositeFirst = -1;
   private static int compositeBuiltMask;
   // members' content versions the composite was built from: the composite is stale as soon as one differs, whatever
   // happened in between (overlay frames without a composite, failed captures)
   private static final int[] COMPOSITE_VERSIONS = new int[6];
   private static int compositeLogBudget = 64;
   private static int lastLoggedCompositeMask = -1;
   private static int churnLogBudget = 64;
   private static long churnWindowStartNs;

   public static boolean compositeStale(int mask) {
      if (mask != compositeBuiltMask || !COMPOSITE_LAYER.hasContent) {
         return true;
      }
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         if ((mask & (1 << i)) != 0 && SCHEDULE_ORDER[i].version != COMPOSITE_VERSIONS[i]) {
            return true;
         }
      }
      return false;
   }

   private static void recordCompositeVersions(int mask) {
      for (int i = 0; i < SCHEDULE_ORDER.length; i++) {
         if ((mask & (1 << i)) != 0) {
            COMPOSITE_VERSIONS[i] = SCHEDULE_ORDER[i].version;
         }
      }
   }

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

   // Pure: leaves the composite at >= limit changes/s, rejoins at <= rejoin changes/s (hysteresis).
   public static boolean churnExcluded(boolean wasExcluded, int churnPerSec, int limit, int rejoin) {
      if (limit <= 0) {
         return false;
      }
      return wasExcluded ? churnPerSec > rejoin : churnPerSec >= limit;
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
      int rejoin = io.github.aeterna.Tunables.hudCompositeChurnRejoin;
      for (HudLayerTarget t : SCHEDULE_ORDER) {
         t.churnPerSec = (int)Math.round(t.windowChanges * 1e9 / elapsed);
         t.windowChanges = 0;
         boolean ex = HudWaveStats.splitChurnLayers && churnExcluded(t.excluded, t.churnPerSec, limit, rejoin);
         if (ex != t.excluded) {
            t.excluded = ex;
            if (churnLogBudget > 0) {
               churnLogBudget--;
               if (io.github.aeterna.Tunables.devLogging) {
                  Aeterna.LOG.info("[HUD][CHURN_SPLIT] layer={} changesPerSec={} limit={} rejoin={} outsideComposite={}", t.name, t.churnPerSec, limit,
                     rejoin, ex);
               }
            }
         }
      }
   }

   private static final int[] REBUILD_COUNTERS = {
      HudWaveStats.REBUILD_HOTBAR, HudWaveStats.REBUILD_THIRD_PARTY, HudWaveStats.REBUILD_ENG_STATIC, HudWaveStats.REBUILD_ENG_SLOW,
      HudWaveStats.REBUILD_ENG_FAST, HudWaveStats.REBUILD_STATIC
   };

   private static int lastPlanTick = Integer.MIN_VALUE;
   private static int lastPlanPackets = Integer.MIN_VALUE;
   // the plan depends on first-person-ness, which changes on the tick AND at a frame start (FramePerspective, L16) or by any mod
   private static boolean lastPlanFirstPerson;
   private static boolean lastCaptureVolatile;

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
         captureGraphics = null;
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
         && layer.blitScale == blitScaleKey()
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
      layer.blitScale = blitScaleKey();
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
      }
      u0 = blitU(x0, target.width, guiW);
      u1 = blitU(x1, target.width, guiW);
      v0 = 1.0F - blitU(y0, target.height, guiH);
      v1 = 1.0F - blitU(y1, target.height, guiH);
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

   // GUI coordinate -> texture coordinate of a capture target. A GUI unit is exactly guiScale pixels in the capture and on
   // screen, so x * guiScale / textureSize maps texel to pixel 1:1; x / guiWidth (guiWidth = ceil(width / scale)) resamples
   // whenever the window size is not a multiple of the scale.
   private static float blitU(int x, int textureSize, int guiSize) {
      return blitU(x, textureSize, guiSize, HudWaveStats.exactBlitUv ? cachedGuiScale : 0);
   }

   public static float blitU(int x, int textureSize, int guiSize, int scale) {
      if (scale > 0 && textureSize > 0) {
         return (float)(x * scale) / (float)textureSize;
      }
      return (float)x / (float)guiSize;
   }

   private static int blitScaleKey() {
      return HudWaveStats.exactBlitUv ? cachedGuiScale : 0;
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
         && layer.blitScale == blitScaleKey()
         && layer.blitTileVersion == layer.tileVersion)) {
         layer.blitTiled = true;
         layer.blitView = colorView;
         layer.blitGuiW = guiW;
         layer.blitGuiH = guiH;
         layer.blitScale = blitScaleKey();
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
         int texW = colorView.texture().getWidth(0);
         int texH = colorView.texture().getHeight(0);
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
               blitU(x0, texW, guiW),
               blitU(x1, texW, guiW),
               1.0F - blitU(y0, texH, guiH),
               1.0F - blitU(y1, texH, guiH),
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
      if (activeThisFrame) {
         for (int i = 0; i < PASS.length; i++) {
            if (PASS[i] && PASS_SEEN[i] && !PASS_VOLATILE[i]) {
               // extracted without anything volatile: captured again from the next frame
               SCHEDULE_ORDER[i].lastVolatile = false;
               SCHEDULE_ORDER[i].invalidate();
               HudWaveStats.inc(HudWaveStats.PASS_THROUGH_EXITS);
            }
         }
         if (passNs != 0L) {
            HudWaveStats.frameCost(HudWaveStats.FC_PASS_THROUGH, passNs);
            passNs = 0L;
         }
      }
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

   // ---- volatile pass-through ----
   // A layer whose last capture was volatile (obfuscated text, third-party volatile output, entity PiP) is recaptured every
   // frame anyway: it is extracted straight into the live GUI state at its own slot instead (exactly vanilla; no capture,
   // clear, flush or blit), with a content hasher on the live state for its range. The first frame it extracts without
   // anything volatile it is marked stale and captured again from the next frame.
   private static final boolean[] PASS = new boolean[6];
   private static final boolean[] PASS_SEEN = new boolean[6];
   private static final boolean[] PASS_VOLATILE = new boolean[6];
   private static final GuiContentHasher PASS_HASHER = new GuiContentHasher();
   private static long passNs;
   private static long passStartNs;

   public static boolean passLive(int layerId) {
      return activeThisFrame && capturingLayer == LAYER_NONE && PASS[scheduleIndexOf(layerId)];
   }

   public static boolean passEngineerLive(int tier) {
      return activeThisFrame && capturingLayer == LAYER_NONE && PASS[engineerIndex(tier)];
   }

   private static int engineerIndex(int tier) {
      return tier == com.engineerclient.hud.EngineerHudCache.TIER_STATIC ? 2 : tier == com.engineerclient.hud.EngineerHudCache.TIER_SLOW ? 3 : 4;
   }

   public static void beginPass(int layerId, GuiGraphicsExtractor graphics) {
      PASS_HASHER.begin();
      ((GuiRenderStateFlag)graphics.guiRenderState).aeterna$setLiveHasher(PASS_HASHER);
      passStartNs = System.nanoTime();
   }

   public static void endPass(int layerId, GuiGraphicsExtractor graphics) {
      endPassAt(scheduleIndexOf(layerId), graphics);
   }

   private static void endPassAt(int idx, GuiGraphicsExtractor graphics) {
      ((GuiRenderStateFlag)graphics.guiRenderState).aeterna$setLiveHasher(null);
      passNs += System.nanoTime() - passStartNs;
      PASS_SEEN[idx] = true;
      PASS_VOLATILE[idx] |= PASS_HASHER.isVolatile();
   }

   // Engineer tier extracted live at its slot (the Dungeon Map then draws its own player markers inline)
   public static void passEngineer(int tier, GuiGraphicsExtractor graphics, DeltaTracker delta) {
      if (tier == com.engineerclient.hud.EngineerHudCache.TIER_STATIC) {
         com.engineerclient.hud.EngineerHudCache.clearLiveMapPlayers();
      }
      graphics.nextStratum();
      beginPass(LAYER_ENGINEER_HUDS, graphics);
      try {
         adm.ec.features.ModuleManager.INSTANCE.renderForCache(graphics, delta.getGameTimeDeltaPartialTick(false), tier);
      } finally {
         endPassAt(engineerIndex(tier), graphics);
      }
   }

   // A hotbar slot inside a passed-through hotbar: kept out of the volatility test when it would be drawn live once captured.
   public static void passSlotBegin(GuiGraphicsExtractor graphics) {
      ((GuiRenderStateFlag)graphics.guiRenderState).aeterna$setLiveHasher(null);
      HotbarLiveSlots.beginMeasure(graphics);
   }

   public static void passSlotEnd(GuiGraphicsExtractor graphics, int x, int y, int seed, ItemStack stack) {
      if (HotbarLiveSlots.endMeasure(graphics, seed, x, y) && !HotbarLiveSlots.eligible(stack)) {
         PASS_VOLATILE[0] = true;
      }
      ((GuiRenderStateFlag)graphics.guiRenderState).aeterna$setLiveHasher(PASS_HASHER);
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
      if (PASS[idx]) {
         return;
      }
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
      if (PASS[idx]) {
         return false;
      }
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
      configureTiles(mc);
      CAPTURE_STATE.reset();
      captureDiscarded = false;
      // every capture is content-hashed while it is extracted (switched off again before its flush renders)
      ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(true);
      int mouseX = (int)mc.mouseHandler.getScaledXPos(mc.getWindow());
      int mouseY = (int)mc.mouseHandler.getScaledYPos(mc.getWindow());
      GuiGraphicsExtractor g = captureGraphics;
      if (g != null && mouseX == captureMouseX && mouseY == captureMouseY && g.guiWidth() == mc.getWindow().getGuiScaledWidth()
         && g.guiHeight() == mc.getWindow().getGuiScaledHeight() && g.scissorStack.peek() == null) {
         g.pose().clear();
         return g;
      }
      g = new GuiGraphicsExtractor(mc, CAPTURE_STATE, mouseX, mouseY);
      captureGraphics = g;
      captureMouseX = mouseX;
      captureMouseY = mouseY;
      return g;
   }

   // one extractor for every capture (fresh one when the mouse or GUI size moved or a capture left a scissor pushed)
   private static @Nullable GuiGraphicsExtractor captureGraphics;
   private static int captureMouseX;
   private static int captureMouseY;

   private static GuiRenderer captureRenderer(Minecraft mc) {
      GuiRenderer renderer = captureRenderer;
      if (renderer == null) {
         // vanilla's five picture-in-picture renderers; fabric_onReady adds every mod-registered one (EC's item states, HUD
         // mods' PiPs) and turns on Fabric's per-frame renderer pools, exactly as on the game's own GuiRenderer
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
         if (renderer instanceof GuiRendererExtensions fabric) {
            fabric.fabric_onReady();
         }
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
      boolean units = layerId == LAYER_HOTBAR_BARS || layerId == LAYER_STATIC_PACKETS;
      boolean allowPartial = partialAllowed && units;
      partialAllowed = false;
      if (allowPartial) {
         int redraw = planPartial(layerId, layer, mc, width, height);
         if (redraw != 0) {
            int r = capturePartial(layerId, layer, redraw, hud, delta, mc, gr, savedMain);
            if (r != PARTIAL_FALLBACK) {
               return r;
            }
         }
      }
      GuiGraphicsExtractor graphics = beginCapture(mc);
      capturingLayer = layerId;
      boolean hotbar = layerId == LAYER_HOTBAR_BARS;
      try {
         if (hotbar) {
            HotbarLiveSlots.beginCapture(false);
         }
         if (units) {
            HudUnitRegions.begin(layerId, false, 0);
         }
         hud.extractRenderState(graphics, delta);
         if (hotbar && HotbarLiveSlots.conflicted(graphics)) {
            // something later in the hotbar layer touches a left-out slot: this capture holds every slot
            ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
            graphics = beginCapture(mc);
            HotbarLiveSlots.beginCapture(true);
            HudUnitRegions.begin(layerId, false, 0);
            hud.extractRenderState(graphics, delta);
         }
         HudUnitRegions.end();
         int result = flushCapturedLayer(layer, graphics, gr, width, height);
         if (hotbar && result != CAPTURE_FAILED) {
            HotbarLiveSlots.commitCapture();
         }
         if (units) {
            if (result == CAPTURE_FAILED) {
               HudUnitRegions.invalidate(layerId);
            } else {
               HudUnitRegions.commitFull(layerId);
            }
         }
         return result;
      } catch (Throwable t) {
         HudUnitRegions.end();
         HudUnitRegions.invalidate(layerId);
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
         captureGraphics = null;
         Aeterna.LOG.warn("RetainedHudCache layer {} capture failed; falling back to live HUD", layerId, t);
         dropContent(layer);
         activeThisFrame = false;
         return CAPTURE_FAILED;
      } finally {
         capturingLayer = LAYER_NONE;
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   // ---- Q17 partial recapture (HudUnitRegions) ----

   /**
    * Units of the layer whose keys moved since its capture (bit per HudUnits unit), 0 if none, or -1 when a partial can't be exact:
    * a LIVE unit (pixels change every frame, so LIVE == LIVE still means "redraw", and its kept pixels are a frame old) anywhere in
    * the layer, or a moved hotbar (live-slot bookkeeping runs only in a full capture).
    */
   static int movedUnits(int layerId, long[] now, long[] atCapture) {
      int moved = 0;
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         if (HudUnits.LAYER[u] != layerId) {
            continue;
         }
         if (now[u] == HudKeys.LIVE || atCapture[u] == HudKeys.LIVE) {
            return -1;
         }
         if (now[u] != atCapture[u]) {
            if (u == HudUnits.U_HOTBAR) {
               return -1;
            }
            moved |= 1 << u;
         }
      }
      return moved;
   }

   // The units to redraw (bit per HudUnits unit) when only unit keys moved, or 0 for a full capture. Leaves the region to clear in
   // clearRegion: the moved units' kept tiles, closed under overlap with every other slot of the layer.
   private static int planPartial(int layerId, HudLayerTarget layer, Minecraft mc, int width, int height) {
      configureTiles(mc);
      if (HudUnitRegions.GEOMETRY[layerId] != HudUnitRegions.geometryKey() || !layer.hasContent || !layer.hasDrawnContent
         || layer.target == null || layer.target.width != width || layer.target.height != height || layer.targetHasDepth
         || layerId == LAYER_HOTBAR_BARS && HotbarLiveSlots.liveMask() != 0) {
         HudUnitRegions.fallbackOther++;
         return 0;
      }
      int moved = movedUnits(layerId, UNIT_KEYS, UNIT_KEYS_AT_CAPTURE);
      if (moved <= 0) {
         HudUnitRegions.fallbackOther++;
         return 0;
      }
      int n = HudUnitRegions.len();
      if (clearRegion.length < n) {
         clearRegion = new long[n];
      } else {
         GuiTileMask.clear(clearRegion, n);
      }
      for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
         if ((moved & 1 << u) != 0) {
            long[] m = HudUnitRegions.MASK[u];
            if (m == null) {
               HudUnitRegions.fallbackOther++;
               return 0;
            }
            orInto(clearRegion, m, n);
         }
      }
      int set = moved;
      boolean grew = true;
      while (grew) {
         grew = false;
         for (int sl = 0; sl < HudUnitRegions.SLOTS; sl++) {
            if (!HudUnitRegions.inLayer(sl, layerId) || sl < HudUnits.UNIT_COUNT && (set & 1 << sl) != 0) {
               continue;
            }
            long[] m = HudUnitRegions.MASK[sl];
            if (m == null || !HudUnitRegions.intersects(m, clearRegion, n)) {
               continue;
            }
            if (sl >= HudUnits.UNIT_COUNT || sl == HudUnits.U_HOTBAR) {
               // shares a tile with elements a partial never redraws (outside any unit, or the hotbar slots)
               HudUnitRegions.fallbackOverlap++;
               return 0;
            }
            set |= 1 << sl;
            orInto(clearRegion, m, n);
            grew = true;
         }
      }
      return set;
   }

   private static void orInto(long[] into, long[] m, int n) {
      for (int i = 0; i < n; i++) {
         into[i] |= m[i];
      }
   }

   private static void configureTiles(Minecraft mc) {
      GuiTileMask.configure(
         mc.getWindow().getGuiScaledWidth(),
         mc.getWindow().getGuiScaledHeight(),
         GuiTileMask.tileFor(io.github.aeterna.Tunables.hudBlitTilePx, mc.getWindow().getGuiScale())
      );
   }

   // Clears clearRegion's tiles in the kept target and re-extracts only the redraw set into it. PARTIAL_FALLBACK = do a full
   // capture instead (nothing was flushed).
   private static int capturePartial(
      int layerId, HudLayerTarget layer, int set, Hud hud, DeltaTracker delta, Minecraft mc, GameRendererHudAccessor gr, RenderTarget savedMain
   ) {
      GuiGraphicsExtractor graphics = beginCapture(mc);
      GuiRenderStateFlag stateFlag = (GuiRenderStateFlag)graphics.guiRenderState;
      int n = HudUnitRegions.len();
      try {
         // clears first, unhashed and unattributed. Same stratum as the units (unit hashes include the stratum index):
         // GuiRenderState puts each later element above the highest node it intersects, and every redrawn element lies in
         // cleared tiles, so it lands above the clears whatever the per-node pipeline sort does.
         stateFlag.aeterna$setContentHashing(false);
         int maxRects = 4 * GuiTileMask.maxRects(HudUnitRegions.cols, HudUnitRegions.rows);
         if (clearRuns.length < maxRects) {
            clearRuns = new int[maxRects];
            clearOpen = new int[maxRects];
         }
         int rects = GuiTileMask.runs(clearRegion, HudUnitRegions.cols, HudUnitRegions.rows, HudUnitRegions.words, clearRuns, clearOpen);
         int ts = HudUnitRegions.tileSize;
         for (int r = 0; r < rects; r++) {
            int o = r * 4;
            graphics.fill(HudPipelines.TILE_CLEAR, clearRuns[o] * ts, clearRuns[o + 1] * ts, (clearRuns[o + 2] + 1) * ts, (clearRuns[o + 3] + 1) * ts, 0xFF000000);
         }
         stateFlag.aeterna$setContentHashing(true);
         capturingLayer = layerId;
         HudUnitRegions.begin(layerId, true, set);
         hud.extractRenderState(graphics, delta);
         HudUnitRegions.end();
         capturingLayer = LAYER_NONE;
         stateFlag.aeterna$setContentHashing(false);
         if (captureDiscarded) {
            captureDiscarded = false;
            CAPTURE_STATE.reset();
            layer.stale = true;
            activeThisFrame = false;
            HudWaveStats.inc(HudWaveStats.DISCARDED_CAPTURES);
            HudUnitRegions.invalidate(layerId);
            return CAPTURE_FAILED;
         }
         if (HudUnitRegions.stray || stateFlag.aeterna$blurRequested() || stateFlag.aeterna$unhookedAdds() > 0) {
            HudUnitRegions.fallbackOther++;
            CAPTURE_STATE.reset();
            return PARTIAL_FALLBACK;
         }
         boolean same = true;
         boolean anyVolatile = false;
         for (int u = 0; u < HudUnits.UNIT_COUNT; u++) {
            if ((set & 1 << u) == 0) {
               continue;
            }
            GuiContentHasher h = HudUnitRegions.HASHER[u];
            if (h.depthPipelines() > 0) {
               HudUnitRegions.fallbackOther++;
               CAPTURE_STATE.reset();
               return PARTIAL_FALLBACK;
            }
            long[] nm = HudUnitRegions.NEW_MASK[u];
            // tiles the unit newly reaches must not belong to a slot this capture does not redraw
            for (int sl = 0; sl < HudUnitRegions.SLOTS; sl++) {
               if (!HudUnitRegions.inLayer(sl, layerId) || sl < HudUnits.UNIT_COUNT && (set & 1 << sl) != 0) {
                  continue;
               }
               long[] m = HudUnitRegions.MASK[sl];
               if (m == null) {
                  continue;
               }
               for (int i = 0; i < n; i++) {
                  if ((nm[i] & ~clearRegion[i] & m[i]) != 0L) {
                     HudUnitRegions.fallbackGrew++;
                     CAPTURE_STATE.reset();
                     return PARTIAL_FALLBACK;
                  }
               }
            }
            if (h.isVolatile()) {
               anyVolatile = true;
            }
            if (h.isVolatile() || h.hash() != HudUnitRegions.HASH[u] || !java.util.Arrays.equals(nm, 0, n, HudUnitRegions.MASK[u], 0, n)) {
               same = false;
            }
         }
         HudUnitRegions.partialCaptures++;
         if (same) {
            // keys moved, pixels did not: the target already holds them
            CAPTURE_STATE.reset();
            HudUnitRegions.partialUnchanged++;
            layer.unchanged++;
            return CAPTURE_UNCHANGED;
         }
         HudUnitRegions.partialTilesCleared += HudUnitRegions.bits(clearRegion, n);
         gr.aeterna$setMainRenderTarget(layer.target);
         flushing = true;
         captureRenderer(mc).render();
         HudUnitRegions.commitPartial(layerId, set);
         commitUnitTiles(layerId, layer, n);
         layer.changed++;
         HudWaveStats.inc(HudWaveStats.CONTENT_CHANGED);
         layer.version++;
         layer.lastVolatile = anyVolatile;
         lastCaptureVolatile = anyVolatile;
         // the layer's whole-state hash no longer describes the target: the next full capture flushes
         layer.contentHashValid = false;
         layer.rebuildCount++;
         return CAPTURE_CHANGED;
      } catch (Throwable t) {
         HudUnitRegions.end();
         HudUnitRegions.invalidate(layerId);
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
         captureGraphics = null;
         Aeterna.LOG.warn("[HUD][PARTIAL] layer {} partial capture failed; falling back to live HUD", layer.name, t);
         dropContent(layer);
         activeThisFrame = false;
         return CAPTURE_FAILED;
      } finally {
         capturingLayer = LAYER_NONE;
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   // layer tiles / bounds after a partial capture = the union of its slots' kept tiles (what the target now holds)
   private static void commitUnitTiles(int layerId, HudLayerTarget layer, int n) {
      if (layer.tiles == null || layer.tiles.length < n) {
         layer.tiles = new long[Math.max(n, 1)];
      } else {
         GuiTileMask.clear(layer.tiles, n);
      }
      for (int sl = 0; sl < HudUnitRegions.SLOTS; sl++) {
         if (HudUnitRegions.inLayer(sl, layerId) && HudUnitRegions.MASK[sl] != null) {
            orInto(layer.tiles, HudUnitRegions.MASK[sl], n);
         }
      }
      int ts = HudUnitRegions.tileSize;
      int c0 = Integer.MAX_VALUE;
      int r0 = Integer.MAX_VALUE;
      int c1 = -1;
      int r1 = -1;
      for (int r = 0; r < HudUnitRegions.rows; r++) {
         for (int c = 0; c < HudUnitRegions.cols; c++) {
            if (GuiTileMask.get(layer.tiles, HudUnitRegions.words, c, r)) {
               c0 = Math.min(c0, c);
               r0 = Math.min(r0, r);
               c1 = Math.max(c1, c);
               r1 = Math.max(r1, r);
            }
         }
      }
      layer.hasDrawnContent = c1 >= 0;
      layer.hasTightBounds = c1 >= 0;
      if (c1 >= 0) {
         Minecraft mc = Minecraft.getInstance();
         layer.bx0 = c0 * ts;
         layer.by0 = r0 * ts;
         layer.bx1 = Math.min((c1 + 1) * ts, mc.getWindow().getGuiScaledWidth());
         layer.by1 = Math.min((r1 + 1) * ts, mc.getWindow().getGuiScaledHeight());
      }
      layer.tileSize = ts;
      layer.tileCols = HudUnitRegions.cols;
      layer.tileRows = HudUnitRegions.rows;
      layer.tileWords = HudUnitRegions.words;
      layer.hasTiles = GuiTileMask.enabled && c1 >= 0;
      layer.tileVersion++;
      GuiTileMask.maskRebuilds++;
   }

   private static int captureEngineerLayer(HudLayerTarget layer, int tier, DeltaTracker delta, Minecraft mc, int width, int height) {
      GameRendererHudAccessor gr = (GameRendererHudAccessor)mc.gameRenderer;
      RenderTarget savedMain = gr.aeterna$getMainRenderTarget();
      GuiGraphicsExtractor graphics = beginCapture(mc);
      capturingLayer = LAYER_ENGINEER_HUDS;
      try {
         long t0 = System.nanoTime();
         com.engineerclient.hud.EngineerHudCache.beginEngineerCapture(tier == com.engineerclient.hud.EngineerHudCache.TIER_STATIC);
         adm.ec.features.ModuleManager.INSTANCE.renderForCache(graphics, delta.getGameTimeDeltaPartialTick(false), tier);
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
               adm.ec.clickgui.HudLayer.INSTANCE.getLastSlowestWidget(),
               String.format(java.util.Locale.ROOT, "%.2f", adm.ec.clickgui.HudLayer.INSTANCE.getLastSlowestWidgetNs() / 1_000_000.0)
            );
         }
         return result;
      } catch (Throwable t) {
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
         captureGraphics = null;
         Aeterna.LOG.warn("RetainedHudCache Engineer layer capture failed; falling back to live HUD", t);
         dropContent(layer);
         activeThisFrame = false;
         return CAPTURE_FAILED;
      } finally {
         capturingLayer = LAYER_NONE;
         flushing = false;
         gr.aeterna$setMainRenderTarget(savedMain);
      }
   }

   // pixels unknown (a flush may have cleared the target): recaptured next frame
   private static void dropContent(HudLayerTarget layer) {
      layer.hasContent = false;
      layer.hasDrawnContent = false;
      layer.contentHashValid = false;
      layer.lastVolatile = false;
      layer.version++;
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
      if (captureDiscarded) {
         captureDiscarded = false;
         stateFlag.aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
         layer.stale = true;
         activeThisFrame = false;
         HudWaveStats.inc(HudWaveStats.DISCARDED_CAPTURES);
         return CAPTURE_FAILED;
      }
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
      layer.lastVolatile = lastCaptureVolatile;
      boolean blur = stateFlag.aeterna$blurRequested();
      boolean wantsDepth = !HudWaveStats.noDepthTargets || blur || hasher != null && hasher.depthPipelines() > 0;
      if (submitted) {
         layer.compared++;
         HudWaveStats.inc(HudWaveStats.CONTENT_COMPARED);
      }
      if (captureUnchanged(
         HudWaveStats.contentHash, layer.hasContent, layer.hasDrawnContent,
         layer.target != null && layer.target.width == width && layer.target.height == height, submitted, volatileContent,
         layer.contentHashValid, layer.contentHash, hash, !wantsDepth || layer.targetHasDepth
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
      layer.version++;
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
      // a depth buffer, once a capture needed one, stays until the target is destroyed (no reallocation per depth flip)
      boolean depth = wantsDepth || layer.targetHasDepth && target != null;
      if (target == null || target.width != width || target.height != height || depth != layer.targetHasDepth) {
         if (target != null) {
            target.destroyBuffers();
         }
         if (depth && HudWaveStats.noDepthTargets && !layer.targetHasDepth) {
            com.mojang.renderpearl.api.pipeline.RenderPipeline p = hasher != null ? hasher.firstDepthPipeline() : null;
            Aeterna.LOG.warn(
               "[HUD][DEPTH_TARGET] layer={} pipeline={} depthElements={} blur={} -> this layer's target gets a D32 depth buffer",
               layer.name, p != null ? p.getLocation() : "-", hasher != null ? hasher.depthPipelines() : -1, blur
            );
         }
         target = new TextureTarget(layer.name, width, height, GpuFormat.RGBA8_UNORM, depth ? GpuFormat.D32_FLOAT : null);
         layer.target = target;
         layer.targetHasDepth = depth;
         layer.allocs++;
         HudWaveStats.inc(HudWaveStats.TARGET_ALLOCS);
      }

      if (depth) {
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

   // ---- Third-party elements attached to roots drawn inside the hotbar / static captures ----
   // Fabric's HudMixin draws them around their vanilla element, so they end up inside that layer's capture, whose key knows
   // nothing about them. Every frame they alone are extracted into the capture state and content-hashed (no GPU work); that
   // hash is the layer's "attached" term, so the layer recaptures (in vanilla draw order) exactly when their output changes.
   // Volatile output (identity-hashed / PiP / obfuscated) changes the term every frame.
   private static boolean probeFailureLogged;

   static long probeAttachedTerm(int[] roots, Minecraft mc, DeltaTracker delta, int hudTick) {
      long always = HudWaveStats.perFrameKeys ? frameCounter : hudTick;
      if (HudRegistryScan.unavailable()) {
         // registry internals unknown: assume attachments change every frame
         return always;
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
            return always;
         }
         long h = hasher.hash();
         if (hasher.isVolatile()) {
            h = GuiContentHasher.mix(h, (int)always);
         }
         return h == 0L ? 1L : h;
      } catch (Throwable t) {
         if (!probeFailureLogged) {
            probeFailureLogged = true;
            Aeterna.LOG.warn("[HUD][ATTACH_PROBE_FAILED] roots={} falling back to per-frame recapture", roots.length, t);
         }
         captureGraphics = null;
         return always;
      } finally {
         capturingLayer = saved;
         ((GuiRenderStateFlag)CAPTURE_STATE).aeterna$setContentHashing(false);
         CAPTURE_STATE.reset();
      }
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

   // Per tick, and in a frame that handled packets: does anything besides the vignette need vanilla's per-frame camera-overlay
   // pass? (spyglass, equipped camera overlays such as the carved pumpkin, powder snow, portal/nausea). Scoping and the camera
   // type change on the client tick; armor and frozen ticks also change when their packets are handled.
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
   private static int tabFpSkinEpoch = Integer.MIN_VALUE;
   private static int tabFpWidth = -1;
   private static Object tabFpObjective;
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
      int skinEpoch = HudVersions.tabSkin;
      if (guiTick == tabFpTick && version == tabFpVersion && skinEpoch == tabFpSkinEpoch && screenWidth == tabFpWidth && objective == tabFpObjective) {
         return tabFp;
      }
      if (version != tabFpVersion) {
         HudWaveStats.inc(HudWaveStats.TAB_VERSION_SEEN);
      }
      if (skinEpoch != tabFpSkinEpoch) {
         if (tabFpSkinEpoch != Integer.MIN_VALUE) {
            HudWaveStats.inc(HudWaveStats.TAB_SKIN_EPOCH_BUMPS);
            HudWaveStats.inc(HudWaveStats.TAB_SKIN_CHANGES);
         }
         tabFpSkinEpoch = skinEpoch;
      }
      tabFpTick = guiTick;
      tabFpVersion = version;
      tabFpWidth = screenWidth;
      tabFpObjective = objective;
      long h = 0x2545F4914F6CDD1DL;
      h = mix(h, version);
      h = mix(h, skinEpoch);
      h = mix(h, screenWidth);
      h = mix(h, System.identityHashCode(objective));
      h = mix(h, Visibility.tabSettingsHash());
      h = mix(h, mc.options.getBackgroundColor(553648127));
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
         captureGraphics = null;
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
