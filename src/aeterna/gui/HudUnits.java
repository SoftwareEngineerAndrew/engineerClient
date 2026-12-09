package io.github.aeterna.gui;

// Vanilla HUD element groups, in vanilla's draw order (Hud.extractRenderState). Each has its own per-frame key (HudKeys);
// a retained layer's key is the mix of its units' keys. Hotbar .. boss bar are consecutive in vanilla (extractHotbarAndDecorations,
// extractEffects, extractBossOverlay) and form the hotbar layer, so effects and the boss bar keep their vanilla z position
// (below the sleep fade, mod HUDs and Engineer HUDs). Demo .. chat form the static layer.
public final class HudUnits {
   public static final int U_HOTBAR = 0;     // extractItemHotbar / SpectatorGui.extractHotbar
   public static final int U_STATUS = 1;     // extractPlayerHealth (armor, hearts, food, air)
   public static final int U_VEHICLE = 2;    // extractVehicleHealth
   public static final int U_CONTEXT = 3;    // contextual bar + experience level
   public static final int U_ITEM_NAME = 4;  // extractSelectedItemName / SpectatorGui.extractAction
   public static final int U_EFFECTS = 5;    // extractEffects
   public static final int U_BOSS = 6;       // extractBossOverlay
   public static final int U_SCOREBOARD = 7; // extractDemoOverlay + extractScoreboardSidebar
   public static final int U_ACTIONBAR = 8;  // extractOverlayMessage
   public static final int U_TITLE = 9;      // extractTitle
   public static final int U_CHAT = 10;      // extractChat
   public static final int UNIT_COUNT = 11;

   public static final String[] NAMES = {
      "hotbar", "status", "vehicle", "context", "itemName", "effects", "boss", "scoreboard", "actionbar", "title", "chat"
   };

   public static final int[] LAYER = {
      RetainedHudCache.LAYER_HOTBAR_BARS, RetainedHudCache.LAYER_HOTBAR_BARS, RetainedHudCache.LAYER_HOTBAR_BARS,
      RetainedHudCache.LAYER_HOTBAR_BARS, RetainedHudCache.LAYER_HOTBAR_BARS, RetainedHudCache.LAYER_HOTBAR_BARS,
      RetainedHudCache.LAYER_HOTBAR_BARS, RetainedHudCache.LAYER_STATIC_PACKETS, RetainedHudCache.LAYER_STATIC_PACKETS,
      RetainedHudCache.LAYER_STATIC_PACKETS, RetainedHudCache.LAYER_STATIC_PACKETS
   };

   private HudUnits() {
   }
}
