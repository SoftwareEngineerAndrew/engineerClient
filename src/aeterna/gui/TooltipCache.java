package io.github.aeterna.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

// Container tooltip cache (hovered slot): the Component lines (ItemTooltipCallback listeners, Hypixel lore) and their
// ClientTooltipComponent conversion are rebuilt only when the key changes:
//   stack identity + component version + TooltipFlag inputs (advanced tooltips, creative) + modifier keys (shift/ctrl/alt
//   tooltips) + screen + epoch (bumped by content owners: Item Protection list edits, price refreshes).
// A build that contains time-animated content (chroma enchants call markAnimated) is never reused.
public final class TooltipCache {
   private static volatile int epoch;
   private static boolean animatedBuild;

   private static @Nullable Object keyStack;
   private static int keyComp;
   private static int keyFlags;
   private static @Nullable Object keyScreen;
   private static int keyEpoch;
   private static boolean keyAnimated;
   private static @Nullable List<Component> lines;
   private static @Nullable List<ClientTooltipComponent> components;
   private static int componentsSize;
   // a consumer mutated the cached component list (size drifted): stop reusing components for the session
   private static boolean componentsUnsafe;
   public static long mutationTripwires;

   private TooltipCache() {
   }

   public static void bumpEpoch() {
      epoch++;
   }

   // called by tooltip contributors whose output depends on time (chroma): the current build is not cacheable
   public static void markAnimated() {
      animatedBuild = true;
   }

   private static int componentVersion(ItemStack stack) {
      return stack.getComponents() instanceof io.github.aeterna.ComponentVersionHolder h ? h.aeterna$componentVersion() : -1;
   }

   private static int flags(@Nullable Minecraft mc) {
      int f = 0;
      if (mc == null) {
         return f;
      }
      if (mc.options.advancedItemTooltips) {
         f |= 1;
      }
      if (mc.player != null && mc.player.isCreative()) {
         f |= 2;
      }
      if (mc.hasShiftDown()) {
         f |= 4;
      }
      if (mc.hasControlDown()) {
         f |= 8;
      }
      if (mc.hasAltDown()) {
         f |= 16;
      }
      return f;
   }

   private static boolean lastLookupHit;
   private static int pendingComp;
   private static int pendingFlags;
   private static int pendingEpoch;

   // Cached lines for this hover, or null -> caller builds them between beginBuild() and store().
   public static @Nullable List<Component> lookup(Object screen, ItemStack stack) {
      lastLookupHit = false;
      if (!HudWaveStats.tooltipCache) {
         return null;
      }
      Minecraft mc = Minecraft.getInstance();
      int comp = componentVersion(stack);
      int f = flags(mc);
      int e = epoch;
      pendingComp = comp;
      pendingFlags = f;
      pendingEpoch = e;
      if (hit(stack, comp, f, screen, e)) {
         HudWaveStats.inc(HudWaveStats.TOOLTIP_HITS);
         lastLookupHit = true;
         return lines;
      }
      HudWaveStats.inc(HudWaveStats.TOOLTIP_MISSES);
      return null;
   }

   // The cache key. comp < 0 = component map without a version (untracked) -> never reused.
   static boolean hit(@Nullable Object stack, int comp, int flags, @Nullable Object screen, int e) {
      return lines != null && !keyAnimated && comp >= 0 && stack == keyStack && comp == keyComp && flags == keyFlags
         && screen == keyScreen && e == keyEpoch;
   }

   static void storeKeyForTest(Object stack, int comp, int flags, Object screen, int e, boolean animated, List<Component> built) {
      keyStack = stack;
      keyComp = comp;
      keyFlags = flags;
      keyScreen = screen;
      keyEpoch = e;
      keyAnimated = animated;
      lines = built;
      components = null;
   }

   static int epochForTest() {
      return epoch;
   }

   public static void beginBuild() {
      animatedBuild = false;
   }

   public static List<Component> store(Object screen, ItemStack stack, List<Component> built) {
      if (!HudWaveStats.tooltipCache) {
         return built;
      }
      boolean animated = animatedBuild;
      animatedBuild = false;
      if (animated) {
         HudWaveStats.inc(HudWaveStats.TOOLTIP_ANIMATED);
      }
      keyStack = stack;
      keyComp = pendingComp;
      keyFlags = pendingFlags;
      keyScreen = screen;
      keyEpoch = pendingEpoch;
      keyAnimated = animated;
      lines = built;
      components = null;
      return built;
   }

   // the lines of this frame came from the cache and their components are built: the tooltip image isn't needed
   public static boolean componentsReady() {
      return lastLookupHit && components != null && !componentsUnsafe && !keyAnimated;
   }

   // Converted components for the cached lines (vanilla: getVisualOrderText -> ClientTooltipComponent.create, image at 1).
   // Returns null when the lines are not the cached ones or reuse is unsafe -> caller uses vanilla's path.
   public static @Nullable List<ClientTooltipComponent> components(List<Component> texts, Optional<TooltipComponent> image) {
      if (!HudWaveStats.tooltipCache || componentsUnsafe || texts != lines || keyAnimated) {
         return null;
      }
      List<ClientTooltipComponent> c = components;
      if (c != null) {
         if (c.size() != componentsSize) {
            componentsUnsafe = true;
            mutationTripwires++;
            io.github.aeterna.Aeterna.LOG.warn("[HUD][TOOLTIP_CACHE] cached tooltip component list was mutated by a consumer; component reuse disabled");
            return null;
         }
         return c;
      }
      ArrayList<ClientTooltipComponent> built = new ArrayList<>(texts.size() + 1);
      for (int i = 0, n = texts.size(); i < n; i++) {
         built.add(ClientTooltipComponent.create(texts.get(i).getVisualOrderText()));
      }
      if (image.isPresent()) {
         built.add(built.isEmpty() ? 0 : 1, ClientTooltipComponent.create(image.get()));
      }
      components = built;
      componentsSize = built.size();
      return built;
   }

   public static void clear() {
      keyStack = null;
      keyScreen = null;
      lines = null;
      components = null;
   }
}
