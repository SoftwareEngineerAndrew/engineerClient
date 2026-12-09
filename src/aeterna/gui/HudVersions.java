package io.github.aeterna.gui;

// Event-driven change counters for retained HUD layers. Bumped by the code that changes the state (packet handlers at
// RETURN, local inventory writes, LeapMenu's packet path), read once per tick/frame by RetainedHudCache/EngineerHudCache
// instead of re-hashing that state every tick. Volatile: some writers (onReceive listeners) run on the netty thread.
public final class HudVersions {
   // Inventory.setItem / setSelectedSlot (packet slot updates, held-slot packet, local clicks and scrolls)
   public static volatile int hotbar;
   // ItemCooldowns.onCooldownStarted / onCooldownEnded (cooldown packet and local expiry)
   public static volatile int cooldowns;
   // ClientPacketListener tab/score/team handlers at RETURN + tab-affecting settings
   public static volatile int tab;
   // gui tick of the last score/objective change; HEARTS tab objective blinks for a vanilla-defined window after it
   public static volatile int tabScoreTick = Integer.MIN_VALUE / 2;
   // explicit "full-screen overlay activity may have changed" marks (LeapMenu pick/clear/teleport)
   public static volatile int overlay;

   private HudVersions() {
   }

   public static void bumpHotbar() {
      hotbar++;
   }

   public static void bumpCooldowns() {
      cooldowns++;
   }

   public static void bumpTab() {
      tab++;
   }

   public static void tabScoreChanged(int guiTick) {
      tabScoreTick = guiTick;
      tab++;
   }

   public static void markOverlayDirty() {
      overlay++;
   }
}
