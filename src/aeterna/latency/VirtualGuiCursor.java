package io.github.aeterna.latency;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import io.github.aeterna.Aeterna;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import org.jspecify.annotations.Nullable;

// MENU_CURSOR_INSTANT_OPEN: keep relative mouse mode for menu frame 0 (no block on Windows raw-input teardown); release OS cursor frame 1
public final class VirtualGuiCursor {
   private static boolean deferredOsRelease;
   private static int deferWaitFrames;
   private static double cursorX;
   private static double cursorY;

   private VirtualGuiCursor() {
   }

   public static boolean isDeferredOsRelease() {
      return deferredOsRelease;
   }

   public static boolean shouldUseInstantOpen(@Nullable Screen screen) {
      return Aeterna.enabled
         && Aeterna.menuCursorMode == Aeterna.MENU_CURSOR_INSTANT_OPEN
         && screen != null;
   }

   public static double clampCoord(double value, double max) {
      if (max <= 0.0) {
         return 0.0;
      }
      return Math.max(0.0, Math.min(max, value));
   }

   public static void beginDeferredOsRelease(Window window, double initialX, double initialY) {
      deferredOsRelease = true;
      deferWaitFrames = 1;
      cursorX = clampCoord(initialX, Math.max(0.0, window.getScreenWidth() - 1.0));
      cursorY = clampCoord(initialY, Math.max(0.0, window.getScreenHeight() - 1.0));
   }

   // true once frame 0 presented -> release OS cursor now
   public static boolean stepDeferredRelease(boolean hasScreen, boolean windowActive, boolean mouseGrabbed) {
      if (!deferredOsRelease) {
         return false;
      }
      if (deferWaitFrames > 0) {
         deferWaitFrames--;
         return false;
      }
      deferredOsRelease = false;
      return hasScreen && windowActive && !mouseGrabbed;
   }

   public static void tickDeferredRelease() {
      if (!deferredOsRelease) {
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      boolean hasScreen = mc != null && mc.gui != null && mc.gui.screen() != null;
      boolean windowActive = mc != null && mc.isWindowActive();
      boolean mouseGrabbed = mc != null && mc.mouseHandler != null && mc.mouseHandler.isMouseGrabbed();
      if (stepDeferredRelease(hasScreen, windowActive, mouseGrabbed) && mc.getWindow() != null) {
         MouseModeState.reset();
         InputConstants.releaseMouse(mc.getWindow(), cursorX, cursorY);
      }
   }

   public static void forceReleaseIfDeferred() {
      if (!deferredOsRelease) {
         return;
      }
      cancelDeferredRelease();
      Minecraft mc = Minecraft.getInstance();
      if (mc != null && mc.getWindow() != null) {
         MouseModeState.reset();
         InputConstants.releaseMouse(mc.getWindow(), cursorX, cursorY);
      }
   }

   public static void cancelDeferredRelease() {
      deferredOsRelease = false;
      deferWaitFrames = 0;
   }

   public static void exitToGrab() {
      cancelDeferredRelease();
   }
}
