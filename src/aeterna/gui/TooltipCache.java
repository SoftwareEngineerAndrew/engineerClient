package io.github.aeterna.gui;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.IntSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.tooltip.ClientTooltipComponent;
import net.minecraft.network.chat.Component;
import net.minecraft.world.inventory.tooltip.TooltipComponent;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

// Container tooltip cache (hovered slot): the Component lines (ItemTooltipCallback listeners, Hypixel lore) and their
// ClientTooltipComponent conversion are rebuilt only when the key changes:
//   stack identity + component version + TooltipFlag inputs (advanced tooltips, creative) + modifier keys (shift/ctrl/alt
//   tooltips) + screen + epoch (bumped by content owners: Item Protection list edits) + every registered contributor's
//   version (async lines: Party Finder stats, item prices; read every lookup, may start the refresh the listener would have).
// A build that contains time-animated content (chroma enchants call markAnimated) is never reused.
public final class TooltipCache {
   private static volatile int epoch;
   private static boolean animatedBuild;

   private static @Nullable Object keyStack;
   private static int keyComp;
   private static int keyFlags;
   private static @Nullable Object keyScreen;
   private static int keyEpoch;
   private static int keyContrib;
   private static boolean keyAnimated;
   private static @Nullable List<Component> lines;
   private static @Nullable List<ClientTooltipComponent> components;
   private static int componentsSize;
   // a consumer mutated the cached component list (size drifted): stop reusing components for the session
   private static boolean componentsUnsafe;
   public static long mutationTripwires;

   private static String[] contributorNames = new String[0];
   private static IntSupplier[] contributorVersions = new IntSupplier[0];
   private static int[] keyVersions = new int[0];
   private static long[] contributorInvalidations = new long[0];
   private static final int[] SCRATCH = new int[16];

   private TooltipCache() {
   }

   public static void bumpEpoch() {
      epoch++;
   }

   // Registers a tooltip contributor whose output changes without the stack / keys / screen changing. version() is called on
   // every container-tooltip lookup (render thread): must be allocation-free and cheap.
   public static synchronized void registerContributor(String name, IntSupplier version) {
      int n = contributorNames.length;
      String[] names = java.util.Arrays.copyOf(contributorNames, n + 1);
      IntSupplier[] versions = java.util.Arrays.copyOf(contributorVersions, n + 1);
      names[n] = name;
      versions[n] = version;
      keyVersions = java.util.Arrays.copyOf(keyVersions, n + 1);
      contributorInvalidations = java.util.Arrays.copyOf(contributorInvalidations, n + 1);
      contributorNames = names;
      contributorVersions = versions;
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

   // Mix of every contributor's current version (0 with the switch off = old key). Fills SCRATCH with the raw versions.
   static int contributorKey() {
      if (!GuiWaveStats.tooltipContributors) {
         return 0;
      }
      IntSupplier[] v = contributorVersions;
      int h = 0x2F0B3A1D;
      for (int i = 0; i < v.length; i++) {
         int x;
         try {
            x = v[i].getAsInt();
         } catch (RuntimeException e) {
            x = 0;
         }
         if (i < SCRATCH.length) {
            SCRATCH[i] = x;
         }
         h = h * 0x01000193 ^ x;
      }
      return h;
   }

   private static boolean lastLookupHit;
   private static int pendingComp;
   private static int pendingFlags;
   private static int pendingEpoch;
   private static int pendingContrib;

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
      int contrib = contributorKey();
      pendingComp = comp;
      pendingFlags = f;
      pendingEpoch = e;
      pendingContrib = contrib;
      if (hit(stack, comp, f, screen, e, contrib)) {
         HudWaveStats.inc(HudWaveStats.TOOLTIP_HITS);
         lastLookupHit = true;
         return lines;
      }
      if (contrib != keyContrib && hit(stack, comp, f, screen, e, keyContrib)) {
         // only a contributor moved: attribute it
         GuiWaveStats.inc(GuiWaveStats.TIP_CONTRIB_INVALIDATIONS);
         int[] kv = keyVersions;
         for (int i = 0; i < kv.length && i < SCRATCH.length; i++) {
            if (kv[i] != SCRATCH[i]) {
               contributorInvalidations[i]++;
            }
         }
      }
      HudWaveStats.inc(HudWaveStats.TOOLTIP_MISSES);
      return null;
   }

   // The cache key. comp < 0 = component map without a version (untracked) -> never reused.
   static boolean hit(@Nullable Object stack, int comp, int flags, @Nullable Object screen, int e, int contrib) {
      return lines != null && !keyAnimated && comp >= 0 && stack == keyStack && comp == keyComp && flags == keyFlags
         && screen == keyScreen && e == keyEpoch && contrib == keyContrib;
   }

   static boolean hit(@Nullable Object stack, int comp, int flags, @Nullable Object screen, int e) {
      return hit(stack, comp, flags, screen, e, 0);
   }

   static void storeKeyForTest(Object stack, int comp, int flags, Object screen, int e, boolean animated, List<Component> built) {
      storeKeyForTest(stack, comp, flags, screen, e, 0, animated, built);
   }

   static void storeKeyForTest(Object stack, int comp, int flags, Object screen, int e, int contrib, boolean animated, List<Component> built) {
      keyStack = stack;
      keyComp = comp;
      keyFlags = flags;
      keyScreen = screen;
      keyEpoch = e;
      keyContrib = contrib;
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
      keyContrib = pendingContrib;
      int[] kv = keyVersions;
      for (int i = 0; i < kv.length && i < SCRATCH.length; i++) {
         kv[i] = SCRATCH[i];
      }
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

   // drops the screen -> menu -> LocalPlayer -> ClientLevel chain
   public static void clear() {
      keyStack = null;
      keyScreen = null;
      lines = null;
      components = null;
   }

   public static void releaseScreen(Object screen) {
      if (keyScreen == screen) {
         clear();
         GuiWaveStats.inc(GuiWaveStats.SCREEN_RELEASES);
      }
   }

   static boolean holdsReferences() {
      return keyStack != null || keyScreen != null || lines != null || components != null;
   }

   public static String contributorsJson() {
      StringBuilder sb = new StringBuilder("{");
      String[] names = contributorNames;
      long[] inv = contributorInvalidations;
      for (int i = 0; i < names.length; i++) {
         if (i > 0) {
            sb.append(", ");
         }
         sb.append('"').append(names[i].replace("\"", "'")).append("\": {\"invalidations\": ").append(i < inv.length ? inv[i] : 0).append('}');
      }
      return sb.append('}').toString();
   }
}
