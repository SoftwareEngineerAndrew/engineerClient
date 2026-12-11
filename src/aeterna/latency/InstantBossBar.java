package io.github.aeterna.latency;

/** L13: boss bars show the server's value at once instead of easing 100 ms (opt-in; LerpingBossEventInstantMixin). */
public final class InstantBossBar {
   public static volatile boolean enabled;
   // getProgress calls answered with the target while vanilla was still easing (draws, plus setProgress's own read: javap @2)
   public static long readsSooner;

   private InstantBossBar() {
   }

   public static final String[] COUNTERS = {"readsSooner"};

   public static long[] counters() {
      return new long[] {readsSooner};
   }

   public static String line() {
      return "Boss bar " + (enabled ? "instant" : "eased") + " sooner " + readsSooner;
   }
}
