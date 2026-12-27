package io.github.aeterna.latency;

import com.mojang.blaze3d.platform.InputConstants;
import com.mojang.blaze3d.platform.Window;
import org.jspecify.annotations.Nullable;

/**
 * Coordinates Instant Menu Cursor: applies game-side cursor release immediately (inside Vanilla + ADM's
 * No-Cursor-Reset wrap) and defers only the slow OS SDL release/warp until right after that frame's present (Q15).
 * While deferred, SDL3 relative-mode deltas (dx, dy) continue updating xpos/ypos cleanly so no movement is dropped.
 */
public final class InstantMenuCursor {
   public static volatile boolean enabled = false;

   private static boolean deferred;
   private static @Nullable Window deferredWindow;
   private static double targetX;
   private static double targetY;

   public static long relMovesApplied;
   public static long cancelledOnGrab;
   public static long fallbackFlushes;

   private InstantMenuCursor() {
   }

   public static boolean isDeferred() {
      return deferred;
   }

   public static double targetX() {
      return targetX;
   }

   public static double targetY() {
      return targetY;
   }

   public static double clampCoord(double value, int screenBound) {
      if (screenBound <= 1) {
         return 0.0;
      }
      double max = screenBound - 1.0;
      if (value < 0.0) {
         return 0.0;
      }
      return Math.min(value, max);
   }

   public static void beginDefer(@Nullable Window window, double x, double y) {
      deferred = true;
      deferredWindow = window;
      targetX = x;
      targetY = y;
   }

   public static void updatePosition(double x, double y) {
      targetX = x;
      targetY = y;
      relMovesApplied++;
   }

   public static boolean cancelOnGrab() {
      if (!deferred) {
         return false;
      }
      deferred = false;
      deferredWindow = null;
      cancelledOnGrab++;
      return true;
   }

   public static void flushIfDeferred(boolean fromPostSubmit) {
      if (!deferred) {
         return;
      }
      Window w = deferredWindow;
      double x = targetX;
      double y = targetY;
      deferred = false;
      deferredWindow = null;
      if (!fromPostSubmit) {
         fallbackFlushes++;
      }
      if (w != null && w.handle() != 0L) {
         long t0 = System.nanoTime();
         InputConstants.releaseMouse(w, x, y);
         // Re-warp after SDL3 relative mouse mode is disabled (MC 26.3 warps before exiting relative mode).
         org.lwjgl.sdl.SDLMouse.SDL_WarpMouseInWindow(w.handle(), (float) x, (float) y);
         CursorReleaseTimer.recordDeferred(System.nanoTime() - t0);
      }
   }

   public static void resetForTest() {
      deferred = false;
      deferredWindow = null;
      targetX = 0.0;
      targetY = 0.0;
      relMovesApplied = 0L;
      cancelledOnGrab = 0L;
      fallbackFlushes = 0L;
   }
}
