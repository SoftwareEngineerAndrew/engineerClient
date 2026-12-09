package io.github.aeterna.gui;

import java.util.List;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElement;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.impl.client.rendering.hud.HudElementRegistryImpl;
import net.fabricmc.fabric.impl.client.rendering.hud.HudLayer;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.resources.Identifier;
import org.jspecify.annotations.Nullable;

// What Fabric's HudElementRegistry actually has attached to each vanilla root, derived from the registry itself (no guess):
// - third-party HUD layer capture is skipped while the SLEEP root (the slot that layer captures) has no non-vanilla element
//   and the player isn't sleeping;
// - hide routing (POV Previews covering the screen) draws a root's attached elements without the vanilla element, which
//   replaces the per-frame replaceElement wrappers PosePov used to install;
// - the camera-overlay fast path only applies while its root has nothing attached.
// Rescanned when a root's layer list changes: size, any entry's identity or removed flag (checked once per HUD tick).
public final class HudRegistryScan {
   public static final int MISC_OVERLAYS = 0;
   public static final int CROSSHAIR = 1;
   public static final int SPECTATOR_MENU = 2;
   public static final int HOTBAR = 3;
   public static final int ARMOR_BAR = 4;
   public static final int HEALTH_BAR = 5;
   public static final int FOOD_BAR = 6;
   public static final int AIR_BAR = 7;
   public static final int MOUNT_HEALTH = 8;
   public static final int INFO_BAR = 9;
   public static final int EXPERIENCE_LEVEL = 10;
   public static final int INFO_BAR_FOREGROUND = 11;
   public static final int HELD_ITEM_TOOLTIP = 12;
   public static final int SPECTATOR_TOOLTIP = 13;
   public static final int MOB_EFFECTS = 14;
   public static final int BOSS_BAR = 15;
   public static final int SLEEP = 16;
   public static final int DEMO_TIMER = 17;
   public static final int SCOREBOARD = 18;
   public static final int OVERLAY_MESSAGE = 19;
   public static final int TITLE_AND_SUBTITLE = 20;
   public static final int CHAT = 21;
   public static final int PLAYER_LIST = 22;
   public static final int SUBTITLES = 23;
   public static final int ROOT_COUNT = 24;

   // Roots rendered inside Hud.extractHotbarAndDecorations (Fabric HudMixin wraps each call inside that method)
   public static final int[] HOTBAR_GROUP = {
      SPECTATOR_MENU, HOTBAR, ARMOR_BAR, HEALTH_BAR, FOOD_BAR, AIR_BAR, MOUNT_HEALTH, INFO_BAR, EXPERIENCE_LEVEL, INFO_BAR_FOREGROUND,
      HELD_ITEM_TOOLTIP, SPECTATOR_TOOLTIP
   };

   // Roots whose vanilla element (and therefore whatever Fabric attached around it) is drawn inside a retained layer capture.
   // Attachments there are probed every frame and become a key term of that layer (RetainedHudCache).
   public static final int[] HOTBAR_LAYER_ROOTS = {
      SPECTATOR_MENU, HOTBAR, ARMOR_BAR, HEALTH_BAR, FOOD_BAR, AIR_BAR, MOUNT_HEALTH, INFO_BAR, EXPERIENCE_LEVEL, INFO_BAR_FOREGROUND,
      HELD_ITEM_TOOLTIP, SPECTATOR_TOOLTIP, MOB_EFFECTS, BOSS_BAR
   };
   public static final int[] STATIC_LAYER_ROOTS = {DEMO_TIMER, SCOREBOARD, OVERLAY_MESSAGE, TITLE_AND_SUBTITLE, CHAT};

   private static final Identifier[] IDS = {
      VanillaHudElements.MISC_OVERLAYS, VanillaHudElements.CROSSHAIR, VanillaHudElements.SPECTATOR_MENU, VanillaHudElements.HOTBAR,
      VanillaHudElements.ARMOR_BAR, VanillaHudElements.HEALTH_BAR, VanillaHudElements.FOOD_BAR, VanillaHudElements.AIR_BAR,
      VanillaHudElements.MOUNT_HEALTH, VanillaHudElements.INFO_BAR, VanillaHudElements.EXPERIENCE_LEVEL,
      // not in the compile-time Fabric API (27.0.x); runtime 27.3.x has it under this id (missing root -> getRoot null -> skipped)
      Identifier.withDefaultNamespace("info_bar_foreground"),
      VanillaHudElements.HELD_ITEM_TOOLTIP, VanillaHudElements.SPECTATOR_TOOLTIP, VanillaHudElements.MOB_EFFECTS, VanillaHudElements.BOSS_BAR,
      VanillaHudElements.SLEEP, VanillaHudElements.DEMO_TIMER, VanillaHudElements.SCOREBOARD, VanillaHudElements.OVERLAY_MESSAGE,
      VanillaHudElements.TITLE_AND_SUBTITLE, VanillaHudElements.CHAT, VanillaHudElements.PLAYER_LIST, VanillaHudElements.SUBTITLES
   };

   private static final HudElement NO_VANILLA = (g, dt) -> {
   };

   @SuppressWarnings("unchecked")
   private static final List<HudLayer>[] LAYERS = new List[ROOT_COUNT];
   private static final long[] LAST_SIG = new long[ROOT_COUNT];
   // non-vanilla, non-removed elements per root, excluding our own Engineer HUD element (rendered by the retained cache)
   private static final int[] ATTACHED = new int[ROOT_COUNT];
   private static boolean resolved;
   private static boolean unavailable;
   private static @Nullable Identifier ownLayer;
   public static long rescans;

   private HudRegistryScan() {
   }

   public static void setOwnLayer(@Nullable Identifier id) {
      ownLayer = id;
      java.util.Arrays.fill(LAST_SIG, Long.MIN_VALUE);
   }

   // Cheap: one identity pass over each root's few entries; full recount only when a root's list changed.
   public static void refresh() {
      if (unavailable) {
         return;
      }
      if (!resolved) {
         try {
            for (int i = 0; i < ROOT_COUNT; i++) {
               HudElementRegistryImpl.RootLayer root = HudElementRegistryImpl.getRoot(IDS[i]);
               LAYERS[i] = root != null ? root.layers() : null;
               LAST_SIG[i] = Long.MIN_VALUE;
            }
            resolved = true;
         } catch (Throwable t) {
            // Fabric internals moved: behave as if every root had third-party content (old behaviour everywhere)
            unavailable = true;
            java.util.Arrays.fill(ATTACHED, 1);
            return;
         }
      }
      for (int i = 0; i < ROOT_COUNT; i++) {
         List<HudLayer> layers = LAYERS[i];
         long sig = signature(layers);
         if (sig != LAST_SIG[i]) {
            LAST_SIG[i] = sig;
            ATTACHED[i] = countAttached(IDS[i], layers);
            rescans++;
         }
      }
   }

   // replaceElement / removeElement swap entries in place (same size): every entry's identity and removed flag
   private static long signature(@Nullable List<HudLayer> layers) {
      if (layers == null) {
         return 0L;
      }
      long h = layers.size();
      for (int i = 0, size = layers.size(); i < size; i++) {
         HudLayer layer = layers.get(i);
         h = (h ^ System.identityHashCode(layer) ^ (layer.isRemoved() ? 0x40000000L : 0L)) * 0x100000001B3L;
      }
      return h;
   }

   // A root's own entry counts as attached once another mod replaced it (element(vanilla) no longer returns vanilla).
   private static boolean replaced(HudLayer layer) {
      return layer.element(NO_VANILLA) != NO_VANILLA;
   }

   private static int countAttached(Identifier rootId, @Nullable List<HudLayer> layers) {
      if (layers == null) {
         return 0;
      }
      int n = 0;
      for (int i = 0, size = layers.size(); i < size; i++) {
         HudLayer layer = layers.get(i);
         if (layer.isRemoved()) {
            continue;
         }
         Identifier id = layer.id();
         if (id.equals(rootId) ? !replaced(layer) : id.equals(ownLayer)) {
            continue;
         }
         n++;
      }
      return n;
   }

   public static int attached(int root) {
      return ATTACHED[root];
   }

   public static boolean unavailable() {
      return unavailable;
   }

   public static int attachedSum(int[] roots) {
      int n = 0;
      for (int root : roots) {
         n += ATTACHED[root];
      }
      return n;
   }

   // Change probe: draws only the third-party elements attached to these roots (no vanilla element, not our own Engineer
   // element) into whatever state the extractor targets, in root order. Returns how many elements were run.
   public static int extractAttachedProbe(int[] roots, GuiGraphicsExtractor graphics, DeltaTracker delta) {
      int ran = 0;
      for (int root : roots) {
         if (ATTACHED[root] == 0) {
            continue;
         }
         List<HudLayer> layers = LAYERS[root];
         if (layers == null) {
            continue;
         }
         Identifier rootId = IDS[root];
         for (int i = 0, size = layers.size(); i < size; i++) {
            HudLayer layer = layers.get(i);
            if (layer.isRemoved()) {
               continue;
            }
            Identifier id = layer.id();
            if (id.equals(rootId) ? !replaced(layer) : id.equals(ownLayer)) {
               continue;
            }
            layer.element(NO_VANILLA).extractRenderState(graphics, delta);
            ran++;
         }
      }
      return ran;
   }

   // Draws only the non-vanilla elements attached to a root (vanilla element hidden). Zero-alloc: attached layers return
   // their element instance; indexed loop over Fabric's ArrayList.
   public static void extractAttachedOnly(int root, GuiGraphicsExtractor graphics, DeltaTracker delta) {
      // our own Engineer HUD element sits under SLEEP (ModuleManager); it must still run in the Fabric-slot (bypass) path
      if (ATTACHED[root] == 0 && root != SLEEP) {
         return;
      }
      List<HudLayer> layers = LAYERS[root];
      if (layers == null) {
         return;
      }
      Identifier rootId = IDS[root];
      for (int i = 0, size = layers.size(); i < size; i++) {
         HudLayer layer = layers.get(i);
         if (layer.isRemoved() || layer.id().equals(rootId)) {
            continue;
         }
         layer.element(NO_VANILLA).extractRenderState(graphics, delta);
      }
   }

   public static void extractAttachedOnly(int[] roots, GuiGraphicsExtractor graphics, DeltaTracker delta) {
      for (int root : roots) {
         extractAttachedOnly(root, graphics, delta);
      }
   }

   public static String toJson() {
      StringBuilder sb = new StringBuilder(256).append("{\"available\": ").append(!unavailable).append(", \"rescans\": ").append(rescans)
         .append(", \"attachedByRoot\": {");
      boolean first = true;
      for (int i = 0; i < ROOT_COUNT; i++) {
         if (ATTACHED[i] == 0) {
            continue;
         }
         if (!first) {
            sb.append(", ");
         }
         first = false;
         sb.append('"').append(IDS[i].getPath()).append("\": ").append(ATTACHED[i]);
      }
      return sb.append("}}").toString();
   }
}
