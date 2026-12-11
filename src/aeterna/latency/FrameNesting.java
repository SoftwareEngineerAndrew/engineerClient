package io.github.aeterna.latency;

import java.util.Locale;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * N01 tripwire: a Minecraft.renderFrame started while another is running. Minecraft.setScreenAndShow does that (Gui.setScreen then
 * renderFrame(false), vanilla's "forcedTick" for loading screens): opening a menu from a key handler rendered a whole extra frame
 * inside pollEvents (10-18 ms on a first open, prof 1210-151716/154018), and per-frame epochs, the late-latch and present ordering
 * saw two frames for one input poll. EC opens screens with Gui.setScreen; this catches any caller (ours or another mod's) that
 * nests a frame again. Render thread only.
 */
public final class FrameNesting {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");
   private static int depth;
   public static long nestedFrames;
   private static boolean logged;

   private FrameNesting() {
   }

   public static void enter() {
      if (depth++ > 0) {
         nestedFrames++;
         if (!logged) {
            logged = true;
            LOG.warn("[LATENCY][NESTED_FRAME] renderFrame started inside another (setScreenAndShow or a forced redraw); first caller:",
               new Throwable("nested renderFrame"));
         }
      }
   }

   public static void exit() {
      if (depth > 0) {
         depth--;
      }
   }

   public static String line() {
      return "nested frames " + nestedFrames;
   }

   public static String toJson() {
      return String.format(Locale.ROOT, "{\"nestedFrames\":%d}", nestedFrames);
   }
}
