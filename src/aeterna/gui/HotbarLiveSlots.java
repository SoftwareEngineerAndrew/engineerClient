package io.github.aeterna.gui;

import io.github.aeterna.mixin.HudWaveAccessor;
import net.minecraft.client.DeltaTracker;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

// Hotbar slots whose item was animated (glint, animated sprite) the last time they were drawn are left out of the hotbar
// capture and drawn by vanilla's own Hud.extractSlot in a stratum right after the hotbar blit, so a glinted hotbar no longer
// recaptures the whole layer every frame. Same pixels as vanilla while nothing drawn later in the hotbar layer touches a live
// slot: every capture watches each skipped slot's rect (its last drawn bounds plus the 16x16 square, 2 GUI units of margin)
// and is redone with every slot in it on a hit; the hotbar stays out of the composite while it has live slots, so the slots
// land between the hotbar and the next layer exactly as in vanilla's order. A slot pops (pickup squeeze) captured.
public final class HotbarLiveSlots {
   static final int SLOTS = 10;
   private static final int MARGIN = 2;
   // ticks a hit (conflict, or a live draw outgrowing its watched rect) keeps every slot in the capture
   private static final int BLOCK_TICKS = 20;

   private static final boolean[] ANIMATED = new boolean[SLOTS];
   private static final boolean[] MEASURED = new boolean[SLOTS];
   private static final int[] CLAIM_X = new int[SLOTS];
   private static final int[] CLAIM_Y = new int[SLOTS];
   private static final int[] X = new int[SLOTS];
   private static final int[] Y = new int[SLOTS];
   // l, t, r, b per slot: last drawn bounds united with the slot square, plus MARGIN
   private static final int[] CLAIM = new int[SLOTS * 4];
   // the rect each live slot was watched with in the capture its pixels are missing from
   private static final int[] WATCHED = new int[SLOTS * 4];
   private static final int[] SPAN = new int[7];

   // slots chosen this frame (part of the hotbar key)
   static int plannedMask;
   // slots the capture in progress leaves out / left out so far
   private static int captureMask;
   private static int skippedMask;
   // slots the current hotbar target lacks: drawn live after its blit
   private static int liveMask;
   private static int blockedUntilTick = Integer.MIN_VALUE;
   private static int hudTick;

   private HotbarLiveSlots() {
   }

   public static int liveMask() {
      return liveMask;
   }

   static boolean eligible(ItemStack stack) {
      return HudWaveStats.liveHotbarSlots && HudWaveStats.hotbarVersioning && hudTick >= blockedUntilTick && !stack.isEmpty() && stack.getPopTime() <= 0;
   }

   // Before the hotbar key: which slots are drawn live this frame.
   static int plan(@Nullable Player camera, int tick, boolean povHide) {
      hudTick = tick;
      int mask = 0;
      if (camera != null && !povHide) {
         for (int i = 0; i < SLOTS; i++) {
            if (ANIMATED[i] && eligible(i < 9 ? camera.getInventory().getItem(i) : camera.getOffhandItem())) {
               mask |= 1 << i;
            }
         }
      }
      plannedMask = mask;
      return mask;
   }

   static void beginCapture(boolean redo) {
      captureMask = redo ? 0 : plannedMask;
      skippedMask = 0;
   }

   // A capture that left slots out and saw a later element touch one: every slot goes back into the capture for a while.
   static boolean conflicted(GuiGraphicsExtractor graphics) {
      if (skippedMask == 0 || !((GuiRenderStateFlag)graphics.guiRenderState).aeterna$watchConflict()) {
         return false;
      }
      HudWaveStats.inc(HudWaveStats.LIVE_SLOT_CONFLICTS);
      blockedUntilTick = hudTick + BLOCK_TICKS;
      return true;
   }

   static void commitCapture() {
      liveMask = skippedMask;
      if (skippedMask != 0) {
         HudWaveStats.inc(HudWaveStats.LIVE_SLOT_CAPTURES);
      }
   }

   static void clear() {
      liveMask = 0;
      plannedMask = 0;
      java.util.Arrays.fill(ANIMATED, false);
      java.util.Arrays.fill(MEASURED, false);
   }

   // Inside the hotbar capture, at each Hud.extractSlot call (seed = slot + 1): true = left out of the capture.
   public static boolean skipInCapture(GuiGraphicsExtractor graphics, int x, int y, int seed) {
      int i = seed - 1;
      if (i < 0 || i >= SLOTS) {
         return false;
      }
      X[i] = x;
      Y[i] = y;
      if ((captureMask & (1 << i)) == 0) {
         return false;
      }
      skippedMask |= 1 << i;
      int o = i * 4;
      if (!MEASURED[i] || CLAIM_X[i] != x || CLAIM_Y[i] != y) {
         square(i, x, y);
      }
      System.arraycopy(CLAIM, o, WATCHED, o, 4);
      ((GuiRenderStateFlag)graphics.guiRenderState).aeterna$watch(WATCHED[o], WATCHED[o + 1], WATCHED[o + 2], WATCHED[o + 3]);
      return true;
   }

   public static void beginMeasure(GuiGraphicsExtractor graphics) {
      ((GuiRenderStateFlag)graphics.guiRenderState).aeterna$beginSpan();
   }

   // After a slot was drawn (captured, passed through or live): animated?, and its rect for the next watch.
   public static boolean endMeasure(GuiGraphicsExtractor graphics, int seed, int x, int y) {
      ((GuiRenderStateFlag)graphics.guiRenderState).aeterna$endSpan(SPAN);
      int i = seed - 1;
      if (i < 0 || i >= SLOTS) {
         return false;
      }
      square(i, x, y);
      MEASURED[i] = true;
      if (SPAN[5] != 0) {
         // an unbounded element can't be watched: never live
         ANIMATED[i] = false;
         return false;
      }
      ANIMATED[i] = SPAN[4] > 0;
      if (SPAN[6] == 0) {
         int o = i * 4;
         CLAIM[o] = Math.min(CLAIM[o], SPAN[0] - MARGIN);
         CLAIM[o + 1] = Math.min(CLAIM[o + 1], SPAN[1] - MARGIN);
         CLAIM[o + 2] = Math.max(CLAIM[o + 2], SPAN[2] + MARGIN);
         CLAIM[o + 3] = Math.max(CLAIM[o + 3], SPAN[3] + MARGIN);
      }
      return ANIMATED[i];
   }

   private static void square(int i, int x, int y) {
      CLAIM_X[i] = x;
      CLAIM_Y[i] = y;
      int o = i * 4;
      CLAIM[o] = x - MARGIN;
      CLAIM[o + 1] = y - MARGIN;
      CLAIM[o + 2] = x + 16 + MARGIN;
      CLAIM[o + 3] = y + 16 + MARGIN;
   }

   // Live pass, right after the hotbar blit: vanilla's extractSlot for every slot the hotbar target lacks, with this frame's
   // stacks at the positions of that capture (positions only move with a key change, which recaptures).
   public static void drawLive(Hud hud, GuiGraphicsExtractor graphics, DeltaTracker delta) {
      int mask = liveMask;
      if (mask == 0) {
         return;
      }
      long t0 = System.nanoTime();
      HudWaveAccessor acc = (HudWaveAccessor)hud;
      Player player = acc.aeterna$cameraPlayer();
      if (player != null) {
         graphics.nextStratum();
         for (int i = 0; i < SLOTS; i++) {
            if ((mask & (1 << i)) == 0) {
               continue;
            }
            ItemStack stack = i < 9 ? player.getInventory().getItem(i) : player.getOffhandItem();
            beginMeasure(graphics);
            acc.aeterna$extractSlot(graphics, X[i], Y[i], delta, player, stack, i + 1);
            endMeasure(graphics, i + 1, X[i], Y[i]);
            int o = i * 4;
            if (SPAN[6] == 0 && (SPAN[5] != 0 || SPAN[0] < WATCHED[o] || SPAN[1] < WATCHED[o + 1] || SPAN[2] > WATCHED[o + 2] || SPAN[3] > WATCHED[o + 3])) {
               // drew outside the rect its capture was checked against: back into the capture from the next frame
               HudWaveStats.inc(HudWaveStats.LIVE_SLOT_EXCEEDS);
               blockedUntilTick = hudTick + BLOCK_TICKS;
            }
            HudWaveStats.inc(HudWaveStats.LIVE_SLOT_DRAWS);
         }
      }
      HudWaveStats.frameCost(HudWaveStats.FC_LIVE_SLOTS, System.nanoTime() - t0);
   }

   static boolean isAnimatedForTest(int slot) {
      return ANIMATED[slot];
   }

   static void setAnimatedForTest(int slot, boolean animated) {
      ANIMATED[slot] = animated;
   }
}
