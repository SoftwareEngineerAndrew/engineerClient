package io.github.aeterna.latency;

import org.jspecify.annotations.Nullable;

// Skips redundant SDL_SetWindowRelativeMouseMode calls; hooks can fire it several times.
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
