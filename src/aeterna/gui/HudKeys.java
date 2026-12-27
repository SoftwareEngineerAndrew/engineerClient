package io.github.aeterna.gui;

import adm.ec.features.impl.skyblock.PlayerDisplay;
import com.engineerclient.misc.ScoreboardLines;
import com.engineerclient.render.ScoreboardNametags;
import com.engineerclient.render.Visibility;
import io.github.aeterna.ItemAppearanceCache;
import io.github.aeterna.mixin.BossHealthOverlayAccessor;
import io.github.aeterna.mixin.ChatComponentAccessor;
import io.github.aeterna.mixin.HudStateAccessor;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.client.AttackIndicatorStatus;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.Hud;
import net.minecraft.client.gui.components.LerpingBossEvent;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.tags.FluidTags;
import net.minecraft.util.ARGB;
import net.minecraft.util.Mth;
import net.minecraft.util.Util;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemCooldowns;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import org.jspecify.annotations.Nullable;

// Per-frame keys of the vanilla HUD units (HudUnits), computed every frame from the inputs vanilla's extraction reads that
// frame (partial tick, Util.getMillis, packets handled this frame, scroll-wheel slot): each key is the set of quantities
// vanilla draws (alphas, pixel widths, sprite choices) using vanilla's formulas, so a layer is recaptured in exactly the
// frames its pixels can change. LIVE = no cheap exact key this frame (spectator hotbar fade, locator / jump bar): the layer
// is recaptured every frame and the content hash decides whether anything is flushed.
public final class HudKeys {
   public static final long LIVE = Long.MIN_VALUE;

   // ---- key terms (attributed per layer capture: HudWaveStats.TERM_CHANGES / prof "unitTerms") ----
   public static final int KT_HB_MODE = 0;
   public static final int KT_HB_SELECTED = 1;
   public static final int KT_HB_ITEMS = 2;
   public static final int KT_HB_IN_PLACE = 3;
   public static final int KT_HB_MODELS = 4;
   public static final int KT_HB_POP = 5;
   public static final int KT_HB_COOLDOWN = 6;
   public static final int KT_HB_ATTACK = 7;
   public static final int KT_ST_MODE = 8;
   public static final int KT_HEARTS = 9;
   public static final int KT_HEART_ANIM = 10;
   public static final int KT_HEALTH_CATCHUP = 11;
   public static final int KT_ARMOR = 12;
   public static final int KT_FOOD = 13;
   public static final int KT_FOOD_JITTER = 14;
   public static final int KT_AIR = 15;
   public static final int KT_VEHICLE = 16;
   public static final int KT_CONTEXT = 17;
   public static final int KT_XP = 18;
   public static final int KT_HIGHLIGHT = 19;
   public static final int KT_EFFECTS = 20;
   public static final int KT_EFFECTS_BLINK = 21;
   public static final int KT_BOSS = 22;
   public static final int KT_SCOREBOARD = 23;
   public static final int KT_SB_SETTINGS = 24;
   public static final int KT_DEMO = 25;
   public static final int KT_ACTIONBAR = 26;
   public static final int KT_TITLE = 27;
   public static final int KT_CHAT = 28;
   public static final int KT_CHAT_FADE = 29;
   public static final int KT_CHAT_OPTIONS = 30;
   public static final int KT_COUNT = 31;
   public static final String[] KT_NAMES = {
      "hbMode", "selected", "items", "itemsInPlace", "itemModels", "pop", "cooldown", "attack", "statusMode", "hearts",
      "heartAnim", "healthCatchUp", "armor", "food", "foodJitter", "air", "vehicle", "context", "xp", "highlight", "effects",
      "effectsBlink", "boss", "scoreboard", "sbSettings", "demo", "actionbar", "title", "chat", "chatFade", "chatOptions"
   };
   public static final int[] TERM_UNIT = {
      HudUnits.U_HOTBAR, HudUnits.U_HOTBAR, HudUnits.U_HOTBAR, HudUnits.U_HOTBAR, HudUnits.U_HOTBAR, HudUnits.U_HOTBAR,
      HudUnits.U_HOTBAR, HudUnits.U_HOTBAR, HudUnits.U_STATUS, HudUnits.U_STATUS, HudUnits.U_STATUS, HudUnits.U_STATUS, HudUnits.U_STATUS,
      HudUnits.U_STATUS, HudUnits.U_STATUS, HudUnits.U_STATUS, HudUnits.U_VEHICLE, HudUnits.U_CONTEXT, HudUnits.U_CONTEXT,
      HudUnits.U_ITEM_NAME, HudUnits.U_EFFECTS, HudUnits.U_EFFECTS, HudUnits.U_BOSS, HudUnits.U_SCOREBOARD, HudUnits.U_SCOREBOARD,
      HudUnits.U_SCOREBOARD, HudUnits.U_ACTIONBAR, HudUnits.U_TITLE, HudUnits.U_CHAT, HudUnits.U_CHAT, HudUnits.U_CHAT
   };

   static final long[] T = new long[KT_COUNT];
   static final long[] T_AT_CAPTURE = new long[KT_COUNT];

   // hotbar slots 0-8 + offhand: per-slot state so a stack is only visually re-hashed when its identity or component version
   // changes (Hypixel resends identical stacks constantly; identical resends must not recapture the unit)
   static final int HOTBAR_SLOTS = 10;
   private static final ItemStack[] SLOT_STACK = new ItemStack[HOTBAR_SLOTS];
   private static final int[] SLOT_VISUAL = new int[HOTBAR_SLOTS];
   private static final int[] SLOT_COMP_VERSION = new int[HOTBAR_SLOTS];
   private static final int[] SLOT_BAR = new int[HOTBAR_SLOTS];
   // slot's model is not stack-only (ItemModelInputs): its identity is re-resolved every frame
   private static final boolean[] SLOT_DYNAMIC = new boolean[HOTBAR_SLOTS];
   // slot is dynamic only because its player-head skin hadn't loaded yet: re-checked once per tick until ready
   private static final boolean[] SLOT_HEAD_PENDING = new boolean[HOTBAR_SLOTS];
   private static final int[] SLOT_HEAD_PROBE_TICK = new int[HOTBAR_SLOTS];
   private static final ModelIdentityKey MODEL_SCRATCH = new ModelIdentityKey();
   private static @Nullable Player slotOwner;
   private static int seenHotbarVersion = Integer.MIN_VALUE;
   private static final MobEffectInstance[] EFFECT_SORT = new MobEffectInstance[64];

   // per-frame cost of the dynamic-model identity re-resolution (prof "frameCost")
   public static long dynamicModelResolves;

   private HudKeys() {
   }

   // ---- pure vanilla formulas (pinned by HudKeysTest against the decompiled 26.3 Hud / ChatComponent / GuiGraphicsExtractor) ----

   // Hud.extractOverlayMessage: alpha of the action bar this frame (0 = not drawn)
   public static int overlayMessageAlpha(int overlayMessageTime, float partialTick) {
      float t = overlayMessageTime - partialTick;
      int alpha = (int)(t * 255.0F / 20.0F);
      return alpha > 255 ? 255 : alpha;
   }

   // Hud.extractOverlayMessage: drawn colour ("now playing" hue animation or white)
   public static int overlayMessageColor(int overlayMessageTime, float partialTick, boolean animate) {
      int alpha = overlayMessageAlpha(overlayMessageTime, partialTick);
      float t = overlayMessageTime - partialTick;
      return animate ? Mth.hsvToArgb(t / 50.0F, 0.7F, 0.6F, alpha) : ARGB.white(alpha);
   }

   // Hud.extractTitle: alpha of title + subtitle this frame
   public static int titleAlpha(int titleTime, int fadeIn, int stay, int fadeOut, float partialTick) {
      float t = titleTime - partialTick;
      int alpha = 255;
      if (titleTime > fadeOut + stay) {
         float time = fadeIn + stay + fadeOut - t;
         alpha = (int)(time * 255.0F / fadeIn);
      }
      if (titleTime <= fadeOut) {
         alpha = (int)(t * 255.0F / fadeOut);
      }
      return Mth.clamp(alpha, 0, 255);
   }

   // Hud.extractSelectedItemName
   public static int toolHighlightAlpha(int toolHighlightTimer) {
      int alpha = (int)(toolHighlightTimer * 256.0F / 10.0F);
      return alpha > 255 ? 255 : alpha;
   }

   // ChatComponent.AlphaCalculator.timeBased
   public static float chatLineAlpha(int ticks, int addedTime) {
      double t = (ticks - addedTime) / 200.0;
      t = 1.0 - t;
      t *= 10.0;
      t = Mth.clamp(t, 0.0, 1.0);
      t *= t;
      return (float)t;
   }

   // GuiGraphicsExtractor.itemDecorations cooldown overlay: top row and height drawn for a cooldown fraction (0 = none)
   public static int cooldownRows(float cooldown) {
      if (cooldown <= 0.0F) {
         return 0;
      }
      int top = Mth.floor(16.0F * (1.0F - cooldown));
      int height = Mth.ceil(16.0F * cooldown);
      return (top << 8) | height | 0x10000;
   }

   // Hud.extractItemHotbar attack indicator: drawn progress rows (0 = not drawn)
   public static int hotbarAttackProgress(float attackStrengthScale) {
      return attackStrengthScale < 1.0F ? (int)(attackStrengthScale * 19.0F) + 1 : 0;
   }

   // Hud.extractAirBubbles: (full, popping position, empty, under water) packed; 0 = not drawn
   public static int airBubbles(int airSupply, int maxAir, boolean underWater) {
      int current = Math.clamp(airSupply, 0, maxAir);
      if (!underWater && current >= maxAir) {
         return 0;
      }
      int full = bubble(current, maxAir, -2);
      int popping = bubble(current, maxAir, 0);
      int empty = 10 - bubble(current, maxAir, current != 0 && underWater ? 1 : 0);
      return 1 | full << 1 | popping << 6 | empty << 11 | (underWater ? 1 << 16 : 0);
   }

   private static int bubble(int current, int max, int offset) {
      return Mth.ceil((float)((current + offset) * 10) / max);
   }

   // Hud.getVehicleMaxHearts
   public static int vehicleMaxHearts(@Nullable LivingEntity vehicle) {
      if (vehicle == null || !vehicle.showVehicleHealth()) {
         return 0;
      }
      int hearts = (int)(vehicle.getMaxHealth() + 0.5F) / 2;
      return Math.min(hearts, 30);
   }

   // shouldAnimateHearts: vanilla hearts move every tick while low (jiggle), regenerating (wave), catching up or blinking
   public static boolean shouldAnimateHearts(
      boolean heartsHidden, boolean hasRegen, float health, float absorption, int displayHealth, long healthBlinkTime, int hudTick
   ) {
      if (heartsHidden) {
         return false;
      }
      if (hasRegen || Mth.ceil(health) + Mth.ceil(absorption) <= 4) {
         return true;
      }
      if (displayHealth != Mth.ceil(health)) {
         return true;
      }
      return healthBlinkTime > hudTick;
   }

   // ---- per-frame unit keys ----

   static long mix(long h, int v) {
      h ^= (v & 0xFFFFFFFFL);
      return h * 0x100000001B3L;
   }

   static long mixLong(long h, long v) {
      h ^= v;
      return h * 0x100000001B3L;
   }

   private static long unitKey(int unit, boolean povHide) {
      long h = 0xCBF29CE484222325L ^ unit;
      for (int i = 0; i < KT_COUNT; i++) {
         if (TERM_UNIT[i] == unit) {
            h = mixLong(h, T[i]);
         }
      }
      h = mix(h, Visibility.INSTANCE.noTextShadow() ? 1 : 0);
      return mix(h, povHide ? 1 : 0);
   }

   // Fills keys[unit] for every vanilla unit (Engineer / third-party slots are keyed elsewhere).
   static void computeVanillaKeys(Minecraft mc, LocalPlayer player, Hud hud, HudStateAccessor acc, DeltaTracker delta, boolean povHide,
                                  long[] keys) {
      java.util.Arrays.fill(T, 0L);
      fullDue = false;
      float partial = delta.getGameTimeDeltaPartialTick(false);
      int hudTick = acc.aeterna$tickCount();
      int hideMask = PlayerDisplay.vanillaHideMask();
      GameType mode = mc.gameMode != null ? mc.gameMode.getPlayerMode() : GameType.SURVIVAL;
      boolean spectator = mode == GameType.SPECTATOR;
      Player camera = mc.getCameraEntity() instanceof Player p ? p : null;

      keyedPlannedMask = HotbarLiveSlots.plan(!spectator && (hideMask & 16) == 0 ? camera : null, hudTick, povHide);
      keyedHideMask = hideMask;
      keyedSpectator = spectator;
      boolean hotbarLive = hotbarTerms(mc, player, camera, delta, partial, hudTick, hideMask, spectator);
      keys[HudUnits.U_HOTBAR] = hotbarLive ? LIVE : unitKey(HudUnits.U_HOTBAR, povHide);

      statusTerms(mc, camera, acc, hudTick, hideMask);
      keys[HudUnits.U_STATUS] = unitKey(HudUnits.U_STATUS, povHide);
      ctxMc = mc;
      ctxCamera = camera;
      ctxAcc = acc;
      ctxHudTick = hudTick;
      ctxHideMask = hideMask;
      ctxPovHide = povHide;

      LivingEntity vehicle = camera != null && camera.getVehicle() instanceof LivingEntity le ? le : null;
      int vehicleHearts = vehicleMaxHearts(vehicle);
      if (vehicleHearts != 0) {
         T[KT_VEHICLE] = mix(mix(1L, vehicleHearts), (int)Math.ceil(vehicle.getHealth()));
      }
      keys[HudUnits.U_VEHICLE] = unitKey(HudUnits.U_VEHICLE, povHide);

      boolean contextLive = contextTerms(mc, player, hideMask);
      keys[HudUnits.U_CONTEXT] = contextLive ? LIVE : unitKey(HudUnits.U_CONTEXT, povHide);

      if (spectator) {
         // SpectatorGui.extractAction fades with Util.getMillis
         keys[HudUnits.U_ITEM_NAME] = LIVE;
      } else {
         int timer = acc.aeterna$toolHighlightTimer();
         ItemStack hl = acc.aeterna$lastToolHighlight();
         if (timer > 0 && hl != null && !hl.isEmpty()) {
            int alpha = toolHighlightAlpha(timer);
            long h = mix(1L, alpha);
            if (alpha > 0) {
               h = mix(h, hoverNameHash(hl));
               h = mix(h, hl.getRarity().ordinal());
               h = mix(h, hl.has(DataComponents.CUSTOM_NAME) ? 1 : 0);
               h = mix(h, mc.gameMode != null && mc.gameMode.canHurtPlayer() ? 1 : 0);
            }
            T[KT_HIGHLIGHT] = h;
         }
         keys[HudUnits.U_ITEM_NAME] = unitKey(HudUnits.U_ITEM_NAME, povHide);
      }

      effectsTerms(mc, player);
      keys[HudUnits.U_EFFECTS] = unitKey(HudUnits.U_EFFECTS, povHide);

      bossTerms(mc, hud);
      keys[HudUnits.U_BOSS] = unitKey(HudUnits.U_BOSS, povHide);

      T[KT_SCOREBOARD] = mix(mix(1L, HudVersions.scoreboard), ScoreboardLines.hideAll ? 1 : 0);
      long s = mix(1L, ScoreboardLines.settingsMask());
      s = mix(s, ScoreboardNametags.moving ? 1 : 0);
      s = mix(s, Visibility.sidebarBack(0, false));
      s = mix(s, Visibility.sidebarBack(0, true));
      s = mix(s, Visibility.sidebarShadow(false) ? 1 : 0);
      s = mix(s, ScoreboardNametags.sidebarFill(0));
      // Options.getBackgroundColor(0.3F / 0.4F) read by displayScoreboardSidebar
      s = mix(s, mc.options.getBackgroundColor(0.3F));
      s = mix(s, mc.options.getBackgroundColor(0.4F));
      T[KT_SB_SETTINGS] = s;
      if (mc.isDemo() && mc.level != null) {
         T[KT_DEMO] = mix(1L, (int)mc.level.getGameTime());
      }
      keys[HudUnits.U_SCOREBOARD] = unitKey(HudUnits.U_SCOREBOARD, povHide);

      actionbarTerm(acc, partial);
      keys[HudUnits.U_ACTIONBAR] = unitKey(HudUnits.U_ACTIONBAR, povHide);

      titleTerm(acc, partial);
      // titles stay drawn while POV Previews covers the screen: no povHide term
      keys[HudUnits.U_TITLE] = unitKey(HudUnits.U_TITLE, false);

      chatTerms(mc, hud, hudTick);
      keys[HudUnits.U_CHAT] = unitKey(HudUnits.U_CHAT, povHide);
   }

   private static void actionbarTerm(HudStateAccessor acc, float partial) {
      boolean hideActionBar = Visibility.hidesActionBar();
      long a = mix(1L, hideActionBar ? 1 : 0);
      if (!hideActionBar) {
         Component overlay = acc.aeterna$overlayMessageString();
         int time = acc.aeterna$overlayMessageTime();
         if (overlay != null && time > 0) {
            int alpha = overlayMessageAlpha(time, partial);
            a = mix(a, alpha);
            if (alpha > 0) {
               a = mix(a, componentHash(overlay));
               a = mix(a, overlayMessageColor(time, partial, acc.aeterna$animateOverlayMessageColor()));
            }
         }
      }
      T[KT_ACTIONBAR] = a;
   }

   private static void titleTerm(HudStateAccessor acc, float partial) {
      T[KT_TITLE] = 0L;
      Component title = acc.aeterna$title();
      int titleTime = acc.aeterna$titleTime();
      if (title != null && titleTime > 0) {
         int alpha = titleAlpha(titleTime, acc.aeterna$titleFadeInTime(), acc.aeterna$titleStayTime(), acc.aeterna$titleFadeOutTime(), partial);
         long t = mix(1L, alpha);
         if (alpha > 0) {
            Component sub = acc.aeterna$subtitle();
            t = mix(t, componentHash(title));
            t = mix(t, componentHash(sub));
         }
         T[KT_TITLE] = t;
      }
   }

   // ---- epoch reuse (HudWaveStats.epochKeys) ----
   // what the last full computeVanillaKeys keyed with; the hotbar terms read the partial tick, a cooldown clock or a dynamic
   // item model (bow pull, compass: camera yaw) while hotbarFrameVariant
   private static int keyedPlannedMask;
   private static int keyedHideMask;
   private static boolean keyedSpectator;
   private static boolean hotbarFrameVariant;
   // world refs cleared: the next frame computes every term
   static boolean fullDue = true;

   // A frame where no epoch moved since the last full computeVanillaKeys (HUD tick, packets, settings, input, screen, GUI
   // size, POV): every term whose inputs are tick / packet / setting / input-driven still holds. Recomputed here: the hotbar
   // live-slot plan (moved by captures), hotbar terms while frame-variant, status (Util.getMillis catch-up; extraction
   // writes displayHealth / lastHealthTime / healthBlinkTime, also in frames drawn live), action bar and title (partial
   // tick; mods set them from tasks), boss bars (progress lerps on Util.getMillis) and chat (mods add lines from tasks).
   static void refreshFrameKeys(Minecraft mc, LocalPlayer player, Hud hud, HudStateAccessor acc, DeltaTracker delta, boolean povHide, long[] keys) {
      // the hide mask reads module state (Player Display enabled, in SkyBlock) that can move outside any epoch
      int hideMask = PlayerDisplay.vanillaHideMask();
      boolean spectator = mc.gameMode != null && mc.gameMode.getPlayerMode() == GameType.SPECTATOR;
      if (hideMask != keyedHideMask || spectator != keyedSpectator) {
         computeVanillaKeys(mc, player, hud, acc, delta, povHide, keys);
         return;
      }
      float partial = delta.getGameTimeDeltaPartialTick(false);
      int hudTick = acc.aeterna$tickCount();
      Player camera = mc.getCameraEntity() instanceof Player p ? p : null;
      int mask = HotbarLiveSlots.plan(!spectator && (hideMask & 16) == 0 ? camera : null, hudTick, povHide);
      if (mask != keyedPlannedMask || hotbarFrameVariant) {
         keyedPlannedMask = mask;
         for (int i = KT_HB_MODE; i <= KT_HB_ATTACK; i++) {
            T[i] = 0L;
         }
         boolean hotbarLive = hotbarTerms(mc, player, camera, delta, partial, hudTick, hideMask, spectator);
         keys[HudUnits.U_HOTBAR] = hotbarLive ? LIVE : unitKey(HudUnits.U_HOTBAR, povHide);
      }
      clearStatusTerms();
      statusTerms(mc, camera, acc, hudTick, hideMask);
      keys[HudUnits.U_STATUS] = unitKey(HudUnits.U_STATUS, povHide);
      ctxMc = mc;
      ctxCamera = camera;
      ctxAcc = acc;
      ctxHudTick = hudTick;
      ctxHideMask = hideMask;
      ctxPovHide = povHide;
      actionbarTerm(acc, partial);
      keys[HudUnits.U_ACTIONBAR] = unitKey(HudUnits.U_ACTIONBAR, povHide);
      titleTerm(acc, partial);
      keys[HudUnits.U_TITLE] = unitKey(HudUnits.U_TITLE, false);
      bossTerms(mc, hud);
      keys[HudUnits.U_BOSS] = unitKey(HudUnits.U_BOSS, povHide);
      T[KT_CHAT] = 0L;
      T[KT_CHAT_FADE] = 0L;
      T[KT_CHAT_OPTIONS] = 0L;
      chatTerms(mc, hud, hudTick);
      keys[HudUnits.U_CHAT] = unitKey(HudUnits.U_CHAT, povHide);
   }

   private static void clearStatusTerms() {
      for (int i = 0; i < KT_COUNT; i++) {
         if (TERM_UNIT[i] == HudUnits.U_STATUS) {
            T[i] = 0L;
         }
      }
   }

   // true = LIVE (spectator hotbar fades with Util.getMillis)
   private static boolean hotbarTerms(Minecraft mc, LocalPlayer player, @Nullable Player camera, DeltaTracker delta, float partial,
                                      int hudTick, int hideMask, boolean spectator) {
      hotbarFrameVariant = false;
      if (spectator) {
         return true;
      }
      if (camera == null) {
         T[KT_HB_MODE] = 1L;
         return false;
      }
      long m = mix(2L, hideMask & 16);
      m = mix(m, System.identityHashCode(camera));
      m = mix(m, camera.getMainArm().ordinal());
      T[KT_HB_MODE] = m;
      if ((hideMask & 16) != 0) {
         return false;
      }
      Inventory inv = camera.getInventory();
      T[KT_HB_SELECTED] = inv.getSelectedSlot() + 1;
      if (HudWaveStats.hotbarVersioning) {
         versionedItemTerms(mc, player, camera, inv, delta, partial, hudTick);
      } else {
         ItemCooldowns cooldowns = player.getCooldowns();
         float cdPartial = delta.getGameTimeDeltaPartialTick(true);
         long h = 1L;
         for (int i = 0; i < HOTBAR_SLOTS; i++) {
            ItemStack stack = i < 9 ? inv.getItem(i) : camera.getOffhandItem();
            h = mixItem(h, stack, cooldowns, cdPartial, partial);
         }
         T[KT_HB_ITEMS] = h;
         T[KT_HB_MODELS] = modelTerm(mc, camera, inv, true);
         hotbarFrameVariant = true;
      }
      if (mc.options.attackIndicator().get() == AttackIndicatorStatus.HOTBAR) {
         T[KT_HB_ATTACK] = hotbarAttackProgress(player.getAttackStrengthScale(0.0F));
      }
      return false;
   }

   // Items without re-hashing stacks every frame: identity + component-version compare per slot (field reads), visual hash
   // only when a slot's stack object or its components changed. Per-frame drawn quantities (pop squeeze, cooldown rows)
   // come from vanilla's formulas with this frame's partial ticks. HudVersions.hotbar is a tripwire only.
   private static void versionedItemTerms(Minecraft mc, LocalPlayer player, Player camera, Inventory inv, DeltaTracker delta, float partial, int hudTick) {
      int version = HudVersions.hotbar;
      boolean versionMoved = version != seenHotbarVersion;
      if (versionMoved) {
         seenHotbarVersion = version;
         HudWaveStats.inc(HudWaveStats.HOTBAR_VERSION_SEEN);
      }
      if (camera != slotOwner) {
         java.util.Arrays.fill(SLOT_STACK, null);
         java.util.Arrays.fill(SLOT_HEAD_PENDING, false);
         slotOwner = camera;
      }
      ItemCooldowns cooldowns = player.getCooldowns();
      boolean cooling = !((io.github.aeterna.mixin.ItemCooldownsAccessor)cooldowns).aeterna$cooldowns().isEmpty();
      float cdPartial = cooling ? delta.getGameTimeDeltaPartialTick(true) : 0.0F;
      long items = 1L;
      long inPlace = 1L;
      long pop = 0L;
      long cd = 0L;
      boolean anyDynamic = false;
      boolean anyPop = false;
      // slots drawn live (HotbarLiveSlots) are not in the capture: only the set itself is keyed
      int live = HotbarLiveSlots.plannedMask;
      items = mix(items, live);
      for (int i = 0; i < HOTBAR_SLOTS; i++) {
         ItemStack s = i < 9 ? inv.getItem(i) : camera.getOffhandItem();
         int compVersion = io.github.aeterna.ItemRoots.componentVersion(s);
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
            int slotMode = s.isEmpty() ? ItemAppearanceCache.SLOT_STACK_ONLY : ItemAppearanceCache.hotbarSlotMode(mc.getItemModelResolver(), s, ItemDisplayContext.GUI, mc.level, camera, i + 1);
            SLOT_DYNAMIC[i] = slotMode != ItemAppearanceCache.SLOT_STACK_ONLY;
            SLOT_HEAD_PENDING[i] = slotMode == ItemAppearanceCache.SLOT_HEAD_PENDING;
            SLOT_HEAD_PROBE_TICK[i] = hudTick;
         } else if (compVersion != SLOT_COMP_VERSION[i] || compVersion < 0 && !s.isEmpty()) {
            // components patched in place (durability, lore...) or untracked component map: re-hash this slot only
            SLOT_COMP_VERSION[i] = compVersion;
            SLOT_VISUAL[i] = s.isEmpty() ? 0 : GuiItemCache.visualFingerprint(s);
            SLOT_BAR[i] = barOf(s);
            int slotMode = s.isEmpty() ? ItemAppearanceCache.SLOT_STACK_ONLY : ItemAppearanceCache.hotbarSlotMode(mc.getItemModelResolver(), s, ItemDisplayContext.GUI, mc.level, camera, i + 1);
            SLOT_DYNAMIC[i] = slotMode != ItemAppearanceCache.SLOT_STACK_ONLY;
            SLOT_HEAD_PENDING[i] = slotMode == ItemAppearanceCache.SLOT_HEAD_PENDING;
            SLOT_HEAD_PROBE_TICK[i] = hudTick;
         } else if (SLOT_HEAD_PENDING[i] && hudTick != SLOT_HEAD_PROBE_TICK[i]) {
            SLOT_HEAD_PROBE_TICK[i] = hudTick;
            int slotMode = ItemAppearanceCache.hotbarSlotMode(mc.getItemModelResolver(), s, ItemDisplayContext.GUI, mc.level, camera, i + 1);
            SLOT_DYNAMIC[i] = slotMode != ItemAppearanceCache.SLOT_STACK_ONLY;
            SLOT_HEAD_PENDING[i] = slotMode == ItemAppearanceCache.SLOT_HEAD_PENDING;
         }
         if ((live & (1 << i)) != 0) {
            continue;
         }
         items = mix(items, SLOT_VISUAL[i]);
         if (s.isEmpty()) {
            inPlace = mix(inPlace, 0);
            continue;
         }
         inPlace = mix(mix(inPlace, s.getCount()), SLOT_BAR[i]);
         anyDynamic |= SLOT_DYNAMIC[i];
         int popTime = s.getPopTime();
         if (popTime > 0) {
            anyPop = true;
            // Hud.extractSlot: pop = popTime - partialTick; squeeze transform drawn while pop > 0
            float p = popTime - partial;
            if (p > 0.0F) {
               pop = mix(mix(pop, i), Float.floatToRawIntBits(p));
            }
         }
         if (cooling) {
            int rows = cooldownRows(cooldowns.getCooldownPercent(s, cdPartial));
            if (rows != 0) {
               cd = mix(mix(cd, i), rows);
            }
         }
      }
      long abilityCdKey = adm.ec.features.player.ItemAbilityCooldown.hotbarCacheKey();
      if (abilityCdKey != 0L) {
         cd = mixLong(cd, abilityCdKey);
      }
      T[KT_HB_ITEMS] = mix(items, HudVersions.settings);
      T[KT_HB_IN_PLACE] = inPlace;
      T[KT_HB_POP] = pop;
      T[KT_HB_COOLDOWN] = cd;
      T[KT_HB_MODELS] = anyDynamic ? modelTerm(mc, camera, inv, false) : 0L;
      hotbarFrameVariant = cooling || anyDynamic || anyPop || abilityCdKey != 0L;
   }

   // Model identity of every slot whose model can change without a stack change (bow pull, compass, clock, keybind / selected
   // / cooldown properties...), resolved like Hud.extractSlot -> GuiGraphicsExtractor.item does (GUI context, holder, seed
   // = slot + 1), straight through ItemModelResolver (never a cache that could hold a stale resolution).
   private static long modelTerm(Minecraft mc, Player camera, Inventory inv, boolean all) {
      long h = 0L;
      for (int i = 0; i < HOTBAR_SLOTS; i++) {
         if (!all && !SLOT_DYNAMIC[i] || (HotbarLiveSlots.plannedMask & (1 << i)) != 0) {
            continue;
         }
         ItemStack s = i < 9 ? inv.getItem(i) : camera.getOffhandItem();
         if (s.isEmpty()) {
            continue;
         }
         mc.getItemModelResolver().updateForTopItem(MODEL_SCRATCH, s, ItemDisplayContext.GUI, mc.level, camera, i + 1);
         dynamicModelResolves++;
         h = mixLong(mix(h, i), MODEL_SCRATCH.identityHash());
      }
      return h;
   }

   private static long mixItem(long h, ItemStack stack, ItemCooldowns cooldowns, float cdPartial, float partial) {
      if (stack.isEmpty()) {
         return mix(h, 0);
      }
      h = mix(h, GuiItemCache.visualFingerprint(stack));
      h = mix(h, stack.getCount());
      h = mix(h, barOf(stack));
      float p = stack.getPopTime() - partial;
      if (p > 0.0F) {
         h = mix(h, Float.floatToRawIntBits(p));
      }
      return mix(h, cooldownRows(cooldowns.getCooldownPercent(stack, cdPartial)));
   }

   private static void statusTerms(Minecraft mc, @Nullable Player camera, HudStateAccessor acc, int hudTick, int hideMask) {
      boolean canHurt = mc.gameMode != null && mc.gameMode.canHurtPlayer();
      if (!canHurt || camera == null) {
         T[KT_ST_MODE] = canHurt ? 2L : 1L;
         return;
      }
      T[KT_ST_MODE] = mix(mix(3L, hideMask & 7), camera.level().getLevelData().isHardcore() ? 1 : 0);
      int vehicleHearts = vehicleMaxHearts(camera.getVehicle() instanceof LivingEntity le ? le : null);
      float health = camera.getHealth();
      float absorption = camera.getAbsorptionAmount();
      int displayHealth = acc.aeterna$displayHealth();
      long healthBlinkTime = acc.aeterna$healthBlinkTime();
      boolean hasRegen = camera.hasEffect(MobEffects.REGENERATION);
      if ((hideMask & 2) == 0 || (hideMask & 1) == 0) {
         // hearts drive the armor row's y too (numHealthRows)
         int type = camera.hasEffect(MobEffects.POISON) ? 1 : camera.hasEffect(MobEffects.WITHER) ? 2 : camera.isFullyFrozen() ? 3 : 0;
         long h = 1L;
         h = mix(h, Mth.ceil(health));
         h = mix(h, Mth.ceil(absorption));
         h = mix(h, Float.floatToRawIntBits((float)camera.getAttributeValue(Attributes.MAX_HEALTH)));
         h = mix(h, displayHealth);
         h = mix(h, type | (hasRegen ? 8 : 0));
         T[KT_HEARTS] = h;
         if (shouldAnimateHearts((hideMask & 2) != 0, hasRegen, health, absorption, displayHealth, healthBlinkTime, hudTick)) {
            T[KT_HEART_ANIM] = hudTick;
         }
         // Hud.extractPlayerHealth: once Util.getMillis() - lastHealthTime > 1000 the displayed health catches up (and the
         // window restarts) in that frame. The capture itself moves lastHealthTime / displayHealth / healthBlinkTime, so the
         // status unit's stored key is re-evaluated after its capture (statusKeyAfterCapture), never one frame later.
         long last = acc.aeterna$lastHealthTime();
         T[KT_HEALTH_CATCHUP] = mixLong(mix(1L, Util.getMillis() - last > 1000L ? 1 : 0), last);
      }
      if ((hideMask & 1) == 0) {
         T[KT_ARMOR] = mix(1L, camera.getArmorValue());
      }
      if (vehicleHearts == 0 && (hideMask & 4) == 0) {
         int food = camera.getFoodData().getFoodLevel();
         float sat = camera.getFoodData().getSaturationLevel();
         long h = mix(1L, food);
         h = mix(h, sat <= 0.0F ? 1 : 0);
         h = mix(h, camera.hasEffect(MobEffects.HUNGER) ? 1 : 0);
         T[KT_FOOD] = h;
         if (sat <= 0.0F && hudTick % (food * 3 + 1) == 0) {
            T[KT_FOOD_JITTER] = hudTick;
         }
      } else {
         T[KT_FOOD] = mix(2L, vehicleHearts);
      }
      int bubbles = airBubbles(camera.getAirSupply(), camera.getMaxAirSupply(), camera.isEyeInFluid(FluidTags.WATER));
      if (bubbles != 0) {
         long h = mix(mix(1L, bubbles), vehicleHearts);
         // empty-bubble wobble: random on even ticks while all 10 are empty
         if (((bubbles >> 11) & 31) == 10) {
            h = mix(h, hudTick);
         }
         T[KT_AIR] = h;
      }
   }

   // context of the last computeVanillaKeys (status re-key after its capture); cleared with the world refs
   private static @Nullable Minecraft ctxMc;
   private static @Nullable Player ctxCamera;
   private static @Nullable HudStateAccessor ctxAcc;
   private static int ctxHudTick;
   private static int ctxHideMask;
   private static boolean ctxPovHide;

   // Hud.extractPlayerHealth writes lastHealth / lastHealthTime / displayHealth / healthBlinkTime while it is extracted: the
   // key stored with a status capture is the one those writes produce, so the next frame doesn't see its own capture as a change.
   static long statusKeyAfterCapture() {
      if (ctxMc == null || ctxAcc == null) {
         return LIVE;
      }
      clearStatusTerms();
      statusTerms(ctxMc, ctxCamera, ctxAcc, ctxHudTick, ctxHideMask);
      return unitKey(HudUnits.U_STATUS, ctxPovHide);
   }

   // true = LIVE (locator bar follows the camera yaw every frame; jump bar charges between ticks)
   private static boolean contextTerms(Minecraft mc, LocalPlayer player, int hideMask) {
      boolean locator = player.connection.getWaypointManager().hasWaypoints();
      boolean jump = player.jumpableVehicle() != null;
      boolean xp = mc.gameMode != null && mc.gameMode.hasExperience();
      // Hud.nextContextualInfoState
      int state;
      if (locator) {
         boolean prioritizeJump = jump && (player.getJumpRidingScale() > 0.0F || player.jumpableVehicle().getJumpCooldown() > 0);
         if (prioritizeJump) {
            state = 3;
         } else {
            state = xp && player.experienceDisplayStartTick + 100 > player.tickCount ? 1 : 2;
         }
      } else if (jump) {
         state = 3;
      } else {
         state = xp ? 1 : 0;
      }
      if (state == 2 || state == 3) {
         return true;
      }
      long c = mix(mix(1L, state), hideMask & 8);
      T[KT_CONTEXT] = c;
      if ((hideMask & 8) == 0) {
         long x = 1L;
         if (state == 1 && player.getXpNeededForNextLevel() > 0) {
            x = mix(x, (int)(player.experienceProgress * 183.0F) + 1);
         }
         if (xp && player.experienceLevel > 0) {
            x = mix(x, player.experienceLevel);
         }
         T[KT_XP] = x;
      }
      return false;
   }

   // Hud.extractEffects: drawn list in vanilla's order (Ordering.natural().reverse(): order depends on durations), sprites,
   // ambient backgrounds and blink alphas; amplifier is not drawn.
   private static void effectsTerms(Minecraft mc, LocalPlayer player) {
      boolean hide = Visibility.hidesPotionHud();
      var effects = player.getActiveEffects();
      net.minecraft.client.gui.screens.Screen screen = mc.gui.screen();
      boolean shown = !effects.isEmpty() && (screen == null || !screen.showsActiveEffects());
      long e = mix(mix(1L, hide ? 1 : 0), shown ? 1 : 0);
      long blink = 0L;
      if (shown && !hide) {
         int n = 0;
         for (MobEffectInstance eff : effects) {
            if (n == EFFECT_SORT.length) {
               break;
            }
            // insertion sort, descending (natural().reverse())
            int j = n++;
            while (j > 0 && EFFECT_SORT[j - 1].compareTo(eff) < 0) {
               EFFECT_SORT[j] = EFFECT_SORT[j - 1];
               j--;
            }
            EFFECT_SORT[j] = eff;
         }
         e = mix(e, mc.isDemo() ? 1 : 0);
         for (int i = 0; i < n; i++) {
            MobEffectInstance eff = EFFECT_SORT[i];
            EFFECT_SORT[i] = null;
            if (!eff.showIcon()) {
               continue;
            }
            e = mix(e, System.identityHashCode(eff.getEffect().value()));
            e = mix(e, eff.isAmbient() ? 1 : 0);
            if (!eff.isAmbient() && eff.endsWithin(200)) {
               int remaining = eff.getDuration();
               int used = 10 - remaining / 20;
               float alpha = Mth.clamp(remaining / 10.0F / 5.0F * 0.5F, 0.0F, 0.5F)
                  + Mth.cos(remaining * (float)Math.PI / 5.0F) * Mth.clamp(used / 10.0F * 0.25F, 0.0F, 0.25F);
               blink = mix(mix(blink, i), Float.floatToRawIntBits(Mth.clamp(alpha, 0.0F, 1.0F)));
            }
         }
      }
      T[KT_EFFECTS] = e;
      T[KT_EFFECTS_BLINK] = blink;
   }

   // BossHealthOverlay.extractRenderState: drawn bars (stops where vanilla stops: a third of the screen height)
   private static void bossTerms(Minecraft mc, Hud hud) {
      Map<UUID, LerpingBossEvent> events = ((BossHealthOverlayAccessor)hud.getBossOverlay()).aeterna$events();
      long b = mix(1L, events.size());
      if (!events.isEmpty()) {
         int guiH = mc.getWindow().getGuiScaledHeight();
         int yOffset = 12;
         for (LerpingBossEvent event : events.values()) {
            b = mix(b, event.getId().hashCode());
            b = mix(b, Mth.lerpDiscrete(event.getProgress(), 0, 182));
            b = mix(b, event.getColor().ordinal());
            b = mix(b, event.getOverlay().ordinal());
            Component name = event.getName();
            b = mix(b, componentHash(name));
            yOffset += 19;
            if (yOffset >= guiH / 3) {
               break;
            }
         }
      }
      T[KT_BOSS] = b;
   }

   // ChatComponent.extractRenderState (BACKGROUND mode): visible lines (identity + vanilla time alpha), scroll, queued
   // count, and every option the layout reads. Hud.extractChat skips it while the chat screen draws the chat.
   private static void chatTerms(Minecraft mc, Hud hud, int hudTick) {
      var chat = hud.getChat();
      if (chat.isChatFocused()) {
         T[KT_CHAT] = 2L;
         return;
      }
      Options o = mc.options;
      long opt = mix(1L, o.chatVisibility().get().ordinal());
      opt = mixLong(opt, Double.doubleToRawLongBits(o.chatOpacity().get()));
      opt = mixLong(opt, Double.doubleToRawLongBits(o.textBackgroundOpacity().get()));
      opt = mixLong(opt, Double.doubleToRawLongBits(o.chatLineSpacing().get()));
      opt = mixLong(opt, Double.doubleToRawLongBits(o.chatScale().get()));
      opt = mixLong(opt, Double.doubleToRawLongBits(o.chatWidth().get()));
      opt = mixLong(opt, Double.doubleToRawLongBits(o.chatHeightUnfocused().get()));
      T[KT_CHAT_OPTIONS] = opt;
      ChatComponentAccessor chatAcc = (ChatComponentAccessor)chat;
      List<GuiMessage.Line> lines = chatAcc.aeterna$trimmedMessages();
      int total = lines.size();
      int scroll = chatAcc.aeterna$chatScrollbarPos();
      long c = mix(mix(1L, total), scroll);
      c = mixLong(c, mc.gui.chatListener().queueSize());
      long fade = 0L;
      // the lines ChatComponent.forEachLine visits: min(total - scroll, getLinesPerPage()) from the scroll position (H-B6:
      // vanilla's own line count, not a fixed 20)
      int visible = Math.min(total - scroll, chat.getLinesPerPage());
      for (int i = 0; i < visible; i++) {
         GuiMessage.Line line = lines.get(i + scroll);
         c = mix(c, System.identityHashCode(line));
         float alpha = chatLineAlpha(hudTick, line.addedTime());
         if (alpha < 1.0F) {
            // fading (or gone: alpha <= 1e-5 is skipped by vanilla, still a distinct drawn state)
            fade = mix(mix(fade, i), Float.floatToRawIntBits(alpha <= 1.0E-5F ? 0.0F : alpha));
         }
      }
      T[KT_CHAT] = c;
      T[KT_CHAT_FADE] = fade;
   }

   // Component.hashCode walks the whole tree and allocates (Objects.hash per node, Style.hashCode's Object[10]) every frame a
   // text is shown. Cached per instance, revalidated by the root's style and sibling count (what an in-place MutableComponent
   // edit changes).
   private static final int HC_SIZE = 16;
   private static final Component[] HC_REF = new Component[HC_SIZE];
   private static final net.minecraft.network.chat.Style[] HC_STYLE = new net.minecraft.network.chat.Style[HC_SIZE];
   private static final int[] HC_SIBLINGS = new int[HC_SIZE];
   private static final int[] HC_HASH = new int[HC_SIZE];
   public static long componentHashMisses;

   static int componentHash(@Nullable Component c) {
      if (c == null) {
         return 0;
      }
      int slot = System.identityHashCode(c) & (HC_SIZE - 1);
      net.minecraft.network.chat.Style style = c.getStyle();
      int siblings = c.getSiblings().size();
      if (HC_REF[slot] == c && HC_STYLE[slot] == style && HC_SIBLINGS[slot] == siblings) {
         return HC_HASH[slot];
      }
      componentHashMisses++;
      int h = c.hashCode();
      HC_REF[slot] = c;
      HC_STYLE[slot] = style;
      HC_SIBLINGS[slot] = siblings;
      HC_HASH[slot] = h;
      return h;
   }

   // the hover name is derived from the stack's components: cached per stack instance and component version
   private static @Nullable ItemStack hoverStack;
   private static int hoverVersion;
   private static int hoverHash;

   private static int hoverNameHash(ItemStack stack) {
      int version = io.github.aeterna.ItemRoots.componentVersion(stack);
      if (stack == hoverStack && version == hoverVersion && version >= 0) {
         return hoverHash;
      }
      hoverStack = stack;
      hoverVersion = version;
      hoverHash = stack.getHoverName().hashCode();
      return hoverHash;
   }


   private static int barOf(ItemStack stack) {
      return stack.isBarVisible() ? (stack.getBarWidth() | (stack.getBarColor() << 4)) : -1;
   }

   // world swap / destroy: drop every reference into the old level's entities and stacks (H-B3)
   static void clearWorldRefs() {
      fullDue = true;
      java.util.Arrays.fill(SLOT_STACK, null);
      java.util.Arrays.fill(EFFECT_SORT, null);
      slotOwner = null;
      ctxCamera = null;
      ctxMc = null;
      ctxAcc = null;
      seenHotbarVersion = Integer.MIN_VALUE;
      MODEL_SCRATCH.clear();
      java.util.Arrays.fill(HC_REF, null);
      java.util.Arrays.fill(HC_STYLE, null);
      hoverStack = null;
   }

   static void resetHotbarSlotsForTest() {
      clearWorldRefs();
   }

   public static long[] termsForTest() {
      return T;
   }
}
