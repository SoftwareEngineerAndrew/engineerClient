package io.github.aeterna.prof;

import java.util.Arrays;

/** Pure helpers of the prof session (no game classes; ProfStatsTest pins them). */
final class ProfStats {
   private ProfStats() {}

   // ZGC/Shenandoah report concurrent work as "... Cycles" next to "... Pauses"; G1 as "G1 Concurrent GC"
   static boolean isConcurrentGcBean(String name) {
      return name.contains("Cycles") || name.contains("Concurrent");
   }

   /** {p50, p99, max, stdev} in ns of v[0..n) (sorts that range); nearest-rank percentiles; zeros when n == 0. */
   static double[] windowStats(long[] v, int n) {
      if (n == 0) {
         return new double[4];
      }
      Arrays.sort(v, 0, n);
      double sum = 0.0;
      for (int i = 0; i < n; i++) {
         sum += v[i];
      }
      double mean = sum / n;
      double ss = 0.0;
      for (int i = 0; i < n; i++) {
         double d = v[i] - mean;
         ss += d * d;
      }
      return new double[]{v[Math.max(0, (int)Math.ceil(0.50 * n) - 1)], v[Math.max(0, (int)Math.ceil(0.99 * n) - 1)], v[n - 1], Math.sqrt(ss / n)};
   }

}
