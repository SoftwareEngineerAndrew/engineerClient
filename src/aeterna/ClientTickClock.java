package io.github.aeterna;

// +1 at the head of every Minecraft.tick(), never reset or rewound. Per-tick cache keys use it: level.getGameTime() is set
// backwards by server time packets, so a stale key could look fresh again. Game thread only.
public final class ClientTickClock {
   private static long ticks;

   private ClientTickClock() {
   }

   public static long now() {
      return ticks;
   }

   public static void advance() {
      ticks++;
   }
}
