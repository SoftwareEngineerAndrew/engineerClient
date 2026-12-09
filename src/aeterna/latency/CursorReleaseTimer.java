package io.github.aeterna.latency;

import java.util.Locale;

// Cost of the OS cursor release (SDL warp + leaving relative mode) on each menu open, render thread only.
public final class CursorReleaseTimer {
   public static long count;
   public static long totalNs;
   public static long maxNs;
   public static long lastNs;
   private static long sessionCount;
   private static long sessionTotalNs;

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

   public static void resetSession() {
      sessionCount = count;
      sessionTotalNs = totalNs;
   }

   public static String line() {
      return String.format(Locale.ROOT, "Cursor release: %d opens, last %.3f ms, avg %.3f ms, max %.3f ms",
         count, lastNs / 1e6, count == 0 ? 0.0 : totalNs / 1e6 / count, maxNs / 1e6);
   }

   public static String toJson() {
      long n = count - sessionCount;
      long t = totalNs - sessionTotalNs;
      return String.format(Locale.ROOT, "{\"releases\": %d, \"avgMs\": %.4f, \"lastMs\": %.4f, \"maxMs\": %.4f}",
         n, n == 0 ? 0.0 : t / 1e6 / n, lastNs / 1e6, maxNs / 1e6);
   }
}
