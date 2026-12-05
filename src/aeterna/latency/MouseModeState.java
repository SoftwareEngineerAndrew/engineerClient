package io.github.aeterna.latency;

import org.jspecify.annotations.Nullable;

// Last SDL relative-mouse state per window; skips redundant SDL_SetWindowRelativeMouseMode (Win32k) calls from multi-call hooks.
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
