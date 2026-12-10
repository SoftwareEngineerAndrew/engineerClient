package io.github.aeterna.latency;

import java.util.Locale;

// Cost of the OS cursor release (SDL warp + leaving relative mode) on each menu open, render thread only.
public final class CursorReleaseTimer {
   public static long count;
   public static long totalNs;
   public static long maxNs;
   public static long lastNs;
   public static long deferredCount;
   public static long deferredTotalNs;
   public static long deferredMaxNs;
   public static long deferredLastNs;
   private static long sessionCount;
   private static long sessionTotalNs;
   private static long sessionDeferredCount;
   private static long sessionDeferredTotalNs;

   private CursorReleaseTimer() {
   }

   public static void record(long ns) {
      count++;
      totalNs += ns;
      lastNs = ns;
      if (ns > maxNs) {
         maxNs = ns;
      }
   }

   public static void recordDeferred(long ns) {
      deferredCount++;
      deferredTotalNs += ns;
      deferredLastNs = ns;
      if (ns > deferredMaxNs) {
         deferredMaxNs = ns;
      }
   }

   public static void resetSession() {
      sessionCount = count;
      sessionTotalNs = totalNs;
      sessionDeferredCount = deferredCount;
      sessionDeferredTotalNs = deferredTotalNs;
   }

   public static String line() {
      if (!InstantMenuCursor.enabled && deferredCount == 0L) {
         return String.format(Locale.ROOT, "Cursor release: %d opens, last %.3f ms, avg %.3f ms, max %.3f ms",
            count, lastNs / 1e6, count == 0 ? 0.0 : totalNs / 1e6 / count, maxNs / 1e6);
      }
      double syncAvg = count == 0 ? 0.0 : totalNs / 1e6 / count;
      double defAvg = deferredCount == 0 ? 0.0 : deferredTotalNs / 1e6 / deferredCount;
      return String.format(Locale.ROOT,
         "Cursor release: %d sync (avg %.3f ms) | %d instant (0 ms pre-submit, post avg %.3f ms max %.3f ms, rel %d)",
         count, syncAvg, deferredCount, defAvg, deferredMaxNs / 1e6, InstantMenuCursor.relMovesApplied);
   }

   public static String toJson() {
      long n = count - sessionCount;
      long t = totalNs - sessionTotalNs;
      long dn = deferredCount - sessionDeferredCount;
      long dt = deferredTotalNs - sessionDeferredTotalNs;
      return String.format(Locale.ROOT,
         "{\"releases\": %d, \"avgMs\": %.4f, \"lastMs\": %.4f, \"maxMs\": %.4f, \"instantEnabled\": %s, \"deferred\": %d, \"deferredAvgMs\": %.4f, \"deferredLastMs\": %.4f, \"deferredMaxMs\": %.4f, \"relMovesApplied\": %d, \"cancelledOnGrab\": %d, \"fallbackFlushes\": %d}",
         n, n == 0 ? 0.0 : t / 1e6 / n, lastNs / 1e6, maxNs / 1e6,
         InstantMenuCursor.enabled, dn, dn == 0 ? 0.0 : dt / 1e6 / dn, deferredLastNs / 1e6, deferredMaxNs / 1e6,
         InstantMenuCursor.relMovesApplied, InstantMenuCursor.cancelledOnGrab, InstantMenuCursor.fallbackFlushes);
   }
}
