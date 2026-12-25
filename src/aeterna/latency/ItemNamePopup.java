package io.github.aeterna.latency;

import io.github.aeterna.gui.HudVersions;
import io.github.aeterna.mixin.HudStateAccessor;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Hud;
import net.minecraft.world.item.ItemStack;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * L04: vanilla starts (or clears) the held-item name popup only in Hud.tick (javap 26.3 Hud.tick @79-210): a scroll or number key
 * in a frame without a tick shows its name up to 50 ms late (avg 25), and EC's Item Name HUD reads the same timer. With this on,
 * every HUD frame start (Hud.extractRenderState HEAD, before the retained HUD's keys) applies vanilla's own predicate:
 * <ul>
 * <li>held item empty: timer 0 (vanilla's next tick does the same);</li>
 * <li>a different item or name than the last highlight: timer = vanilla's start value + 1 and last = this stack, so the next tick
 * sees the same stack, counts down once, and from then on the timer equals vanilla's exactly;</li>
 * <li>otherwise nothing (vanilla's tick keeps counting down).</li>
 * </ul>
 * The same stack object always passes vanilla's predicate, so a frame with nothing new costs one reference compare. HUD only.
 */
public final class ItemNamePopup {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");

   public static volatile boolean enabled = true;
   public static long startedSooner;
   public static long clearedSooner;
   private static boolean failed;

   static final int NOTHING = 0, CLEAR = 1, START = 2;

   private ItemNamePopup() {
   }

   /** Vanilla Hud.tick's branch for this frame's stack, minus what the tick would do anyway (count down). */
   static int decide(boolean sameStack, boolean itemEmpty, boolean lastEmpty, int timer, boolean sameItemAndName) {
      if (sameStack) {
         return NOTHING;
      }
      if (itemEmpty) {
         return timer != 0 || !lastEmpty ? CLEAR : NOTHING;
      }
      return !lastEmpty && sameItemAndName ? NOTHING : START;
   }

   public static void beforeHud(Hud hud, Minecraft mc) {
      if (!enabled || failed || mc.player == null) {
         return;
      }
      try {
         HudStateAccessor acc = (HudStateAccessor)hud;
         ItemStack item = mc.player.getInventory().getSelectedItem();
         ItemStack last = acc.aeterna$lastToolHighlight();
         if (item == last) {
            return;
         }
         boolean itemEmpty = item.isEmpty();
         boolean lastEmpty = last == null || last.isEmpty();
         int timer = acc.aeterna$toolHighlightTimer();
         boolean same = !itemEmpty && !lastEmpty && item.is(last.getItem()) && item.getHoverName().equals(last.getHoverName());
         switch (decide(false, itemEmpty, lastEmpty, timer, same)) {
            case CLEAR -> {
               acc.aeterna$setToolHighlightTimer(0);
               acc.aeterna$setLastToolHighlight(item);
               clearedSooner++;
               HudVersions.inputHandled();
            }
            case START -> {
               acc.aeterna$setToolHighlightTimer((int)(40.0 * mc.options.notificationDisplayTime().get()) + 1);
               acc.aeterna$setLastToolHighlight(item);
               startedSooner++;
               HudVersions.inputHandled();
            }
            default -> {
            }
         }
      } catch (Throwable t) {
         failed = true;
         LOG.error("[LATENCY][ITEM_NAME_POPUP][FAILED] off until restart; the popup stays on vanilla's tick", t);
      }
   }

   public static final String[] COUNTERS = {"startedSooner", "clearedSooner"};

   public static long[] counters() {
      return new long[] {startedSooner, clearedSooner};
   }

   public static String toJson() {
      return "\"enabled\": " + enabled + ", \"failed\": " + failed;
   }

   public static String line() {
      return String.format(Locale.ROOT, "Item name %s start %d clear %d%s", enabled ? "on" : "off", startedSooner, clearedSooner, failed ? " FAILED" : "");
   }
}
