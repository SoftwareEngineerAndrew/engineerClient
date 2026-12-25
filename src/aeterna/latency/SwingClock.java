package io.github.aeterna.latency;

import io.github.aeterna.FrameClock;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;

/**
 * L02: vanilla's swing (LivingEntity$SwingState, javap 26.3) zeroes its tick counter at start and each tick sets
 * animation = min(ticks / duration, 1), so the first tick after a start yields 0: the arm stays still one whole tick (your swing
 * 50 ms, another player's swing the rest of the current tick + 50 ms). The displayed value is the per-tick lerp of that line.
 *
 * <p>This clock is the same line read from the start event instead of from the tick after it: p = ticks since the start.
 * <ul>
 * <li>fresh swing (or restart from rest): value = p / d for p &lt; d, then 0 (rest);</li>
 * <li>restart mid-swing at value a &gt; 0 (vanilla keeps its animation when the swing is the same, and wraps a to 1 over the next
 * tick): value = a + (1 - a) p for p &lt; 1, then (p - 1) / d, then 0.</li>
 * </ul>
 * Same curve and length as vanilla, earlier by the dead time; vanilla's own state (ticks, restart rules, isSwinging) is untouched.
 * Visual only: swing packets and attack strength do not read it. EC Item Animations' first-person copy uses it too.
 */
public final class SwingClock {
   public static volatile boolean enabled = true;

   public static long freshStarts;
   public static long carryStarts;
   public static long eventFrames;
   public static long itemAnimStarts;

   private static final long VANILLA_TICK_NS = 50_000_000L;

   private SwingClock() {
   }

   /** Ticks since the start: frames all sample the frame start, like the rest of the frame. */
   public static double ticksSince(long startNs) {
      long f = FrameClock.frameStartNs();
      long now = f != 0L ? f : System.nanoTime();
      return Math.max(0L, now - startNs) / (double)tickNs();
   }

   // the client tick length (the level's tick rate manager; 50 ms when there is none)
   static long tickNs() {
      ClientLevel level = Minecraft.getInstance().level;
      long n = level == null ? 0L : level.tickRateManager().nanosecondsPerTick();
      return n > 0L ? n : VANILLA_TICK_NS;
   }

   /** carry &lt;= 0 = fresh start. Returns the swing value, 0 once the swing is over. */
   public static float value(double p, double durationTicks, float carry) {
      if (carry > 0f) {
         if (p < 1.0) {
            return (float)(carry + (1.0 - carry) * p);
         }
         p -= 1.0;
      }
      return p < durationTicks ? (float)(p / durationTicks) : 0f;
   }

   /** The carry for a restart: the value shown right now if it is mid-swing, else a fresh start. */
   public static float carryAt(double p, double durationTicks, float carry) {
      float v = value(p, durationTicks, carry);
      return v > 0f ? v : -1f;
   }

   public static final String[] COUNTERS = {"freshStarts", "carryStarts", "eventFrames", "itemAnimStarts"};

   public static long[] counters() {
      return new long[] {freshStarts, carryStarts, eventFrames, itemAnimStarts};
   }

   public static String toJson() {
      return "\"enabled\": " + enabled;
   }

   public static String line() {
      return String.format(Locale.ROOT, "Swing %s fresh %d carry %d frames %d ec %d", enabled ? "on" : "off", freshStarts, carryStarts, eventFrames,
         itemAnimStarts);
   }
}
