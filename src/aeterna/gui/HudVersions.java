package io.github.aeterna.gui;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.VarHandle;

// Event-driven change counters for retained HUD units and every other reader of the same state (single source of truth:
// ScoreboardLines, ADR's HudCapture, MapPrediction and the tab layer all read these; HudPacketVersionMixin is the only
// writer for the packet-driven ones). Bumped by the code that changes the state, read once per frame.
// Volatile: some writers (onReceive listeners) run on the netty thread; those go through the atomic bump below.
public final class HudVersions {
   // Inventory.setItem / setSelectedSlot. Not a key term (the hotbar key re-reads slot identities every frame): kept as a
   // tripwire that counts slot identity changes no write path announced (hotbarUnversionedChanges in prof).
   public static volatile int hotbar;
   // sidebar scoreboard: score / reset-score / objective / display-objective / team handlers at RETURN (client thread)
   public static volatile int scoreboard;
   // tab list: player info update/remove, header/footer, team handlers + score/objective handlers (tabScoreChanged)
   public static volatile int tab;
   // tab list player skin downloads completing off-thread (SkinManager.get future completion)
   public static volatile int tabSkin;
   // gui tick of the last score/objective change; HEARTS tab objective blinks for a vanilla-defined window after it
   public static volatile int tabScoreTick = Integer.MIN_VALUE / 2;
   // Gui.setScreen transitions (client thread): lets screen-gated overlays & HUDs react the frame a screen closes
   public static volatile int screen;
   // explicit "full-screen overlay activity may have changed" marks (LeapMenu pick/clear/teleport; netty thread too)
   public static volatile int overlay;
   // client-thread packets handled (PacketProcessor queue drains): EngineerHudCache.oncePerTick re-reads mod state after any
   // packet, not only on the tick (mod state changes when a chat/scoreboard/title packet is handled, which is every frame)
   public static volatile int packets;
   // SubscribeWhile.changed(): a module or setting toggled (client thread); per-epoch caches of rules that read settings
   public static int settings;
   // key, char, mouse-button and scroll events handled (client thread): state they change between ticks (scroll moves the
   // selected slot, a key toggles a module) re-keys the HUD in the same frame
   public static int input;
   // client-thread mod data that no packet, tick, setting or input announces (a websocket message handed to the client
   // thread, e.g. Melody rows): part of EngineerHudCache's epoch, so a widget reading it rehashes the frame it changes (L18)
   public static int data;

   private static final VarHandle OVERLAY;
   private static final VarHandle TAB_SKIN;

   static {
      try {
         OVERLAY = MethodHandles.lookup().findStaticVarHandle(HudVersions.class, "overlay", int.class);
         TAB_SKIN = MethodHandles.lookup().findStaticVarHandle(HudVersions.class, "tabSkin", int.class);
      } catch (ReflectiveOperationException e) {
         throw new ExceptionInInitializerError(e);
      }
   }

   private HudVersions() {
   }

   // client thread only: callers hand off-thread data over first (mc.execute), so the state it announces never races the HUD
   public static void dataChanged() {
      data++;
      HudWaveStats.inc(HudWaveStats.DATA_EPOCH_BUMPS);
   }

   public static void bumpHotbar() {
      hotbar++;
   }

   // client thread only (handler RETURN)
   public static void scoreboardChanged() {
      scoreboard++;
   }

   public static void bumpTab() {
      tab++;
   }

   // atomic: SkinManager.get CompletableFuture completion runs on skin worker threads
   public static void bumpTabSkin() {
      TAB_SKIN.getAndAdd(1);
   }

   public static void tabScoreChanged(int guiTick) {
      tabScoreTick = guiTick;
      tab++;
   }

   public static void screenChanged() {
      screen++;
      markOverlayDirty();
   }

   // atomic: LeapMenu calls this from the netty thread (teleport packet listener) as well as the client thread
   public static void markOverlayDirty() {
      OVERLAY.getAndAdd(1);
   }

   public static void settingsChanged() {
      settings++;
   }

   public static void inputHandled() {
      input++;
   }

   // client thread only (PacketProcessor.processQueuedPackets)
   public static void packetHandled() {
      packets++;
   }
}
