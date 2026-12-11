package io.github.aeterna.latency;

/** L13: boss bars show the server's value at once instead of easing 100 ms (opt-in; LerpingBossEventInstantMixin). */
public final class InstantBossBar {
   public static volatile boolean enabled;
   // reads that returned the target while vanilla was still easing
   public static long framesSooner;

   private InstantBossBar() {
   }

   public static final String[] COUNTERS = {"framesSooner"};

   public static long[] counters() {
      return new long[] {framesSooner};
   }

   public static String line() {
      return "Boss bar " + (enabled ? "instant" : "eased") + " sooner " + framesSooner;
   }
}
