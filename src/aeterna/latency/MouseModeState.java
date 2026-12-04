package io.github.aeterna.latency;

import org.jspecify.annotations.Nullable;

/**
 * Tracks the last known SDL relative-mouse-mode state per window handle so redundant
 * {@code SDL_SetWindowRelativeMouseMode} Win32k calls (e.g. from multi-call mixin hooks)
 * are skipped without changing behavior.
 */
public final class MouseModeState {
   private static long trackedHandle;
   private static @Nullable Boolean relativeMode;

   private MouseModeState() {
   }

   public static boolean shouldSkipSdlCall(long handle, boolean targetRelativeMode) {
      return handle != 0L && handle == trackedHandle && relativeMode != null && relativeMode == targetRelativeMode;
   }

   public static void recordSdlMode(long handle, boolean actualRelativeMode) {
      if (handle != 0L) {
         trackedHandle = handle;
         relativeMode = actualRelativeMode;
      }
   }

   public static void reset() {
      trackedHandle = 0L;
      relativeMode = null;
   }
}
