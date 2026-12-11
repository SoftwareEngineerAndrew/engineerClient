package io.github.aeterna.latency;

import io.github.aeterna.Aeterna;
import io.github.aeterna.FrameClock;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;

/**
 * Diagnostic for "the first-person hand freezes after a left click, then plays only the end of the swing": one trace per attack,
 * from the mouse press through Minecraft.startAttack (processed at the next client tick) and the local player's swing start, then
 * every frame the hand renderer draws until the swing is over: the swing value vanilla's state gives (SwingClock applied), the value
 * the hand is drawn with (EC Item Animations may replace it), and the main hand's equip height (a server item update re-equips the
 * item: the hand dips and rises). Logs only; changes nothing. Render thread.
 *
 * <p>Lines: [SWING][PRESS] / [SWING][ATTACK] / [SWING][START] / [SWING][FRAME] / [SWING][END]. Filter with grep '\[SWING\]'.
 */
public final class SwingTrace {
   public static volatile boolean enabled = false;

   public static long traces;
   public static long frames;
   public static long swingsRefused;
   public static long noMotionTraces;

   private static long pressNs;
   private static int pressButton = -1;
   private static long attackNs;
   private static long swingNs;
   private static boolean tracing;
   private static int traceFrames;
   private static long firstMotionNs;
   private static float firstMotionShown;
   private static float maxStep;
   private static float lastShown;
   private static long lastFrame = -1L;

   private SwingTrace() {
   }

   private static double ms(long fromNs, long toNs) {
      return fromNs == 0L ? -1.0 : (toNs - fromNs) / 1_000_000.0;
   }

   /** MouseHandler.onButton HEAD, press only. */
   public static void press(int button) {
      if (!enabled) {
         return;
      }
      pressNs = System.nanoTime();
      pressButton = button;
      Aeterna.LOG.info("[SWING][PRESS] button={} frame={}", button, FrameClock.frames());
   }

   /** Minecraft.startAttack HEAD. */
   public static void attack() {
      if (!enabled) {
         return;
      }
      long now = System.nanoTime();
      if (tracing) {
         end("nextAttack");
      }
      attackNs = now;
      swingNs = 0L;
      tracing = true;
      traceFrames = 0;
      firstMotionNs = 0L;
      firstMotionShown = 0f;
      maxStep = 0f;
      lastShown = 0f;
      traces++;
      Minecraft mc = Minecraft.getInstance();
      Aeterna.LOG.info("[SWING][ATTACK] pressToAttackMs={} button={} hit={} frame={}", String.format(Locale.ROOT, "%.2f", ms(pressNs, now)), pressButton,
         mc.hitResult == null ? "none" : mc.hitResult.getType(), FrameClock.frames());
      pressNs = 0L;
   }

   /** LivingEntity.swing(hand, animation, broadcast) RETURN for the local player. */
   public static void swing(Object entity, Object hand, boolean started) {
      if (!enabled || !(entity instanceof LocalPlayer)) {
         return;
      }
      long now = System.nanoTime();
      if (!started) {
         swingsRefused++;
      }
      if (started) {
         swingNs = now;
      }
      Aeterna.LOG.info("[SWING][START] attackToSwingMs={} started={} hand={} tracing={} frame={}", String.format(Locale.ROOT, "%.2f", tracing ? ms(attackNs, now) : -1.0),
         started, hand, tracing, FrameClock.frames());
   }

   /** The hand renderer's swing read (HeldItemRenderMixin): vanilla = the state's value, shown = what the hand is drawn with. */
   public static void frame(float vanilla, float shown, float mainHeight, float oldMainHeight) {
      if (!tracing || !enabled) {
         return;
      }
      long f = FrameClock.frames();
      if (f == lastFrame) {
         return;
      }
      lastFrame = f;
      long now = FrameClock.frameStartNs();
      traceFrames++;
      frames++;
      if (shown > 0f && firstMotionNs == 0L) {
         firstMotionNs = now;
         firstMotionShown = shown;
      }
      float step = Math.abs(shown - lastShown);
      if (step > maxStep) {
         maxStep = step;
      }
      lastShown = shown;
      Aeterna.LOG.info("[SWING][FRAME] frame={} sinceAttackMs={} sinceSwingMs={} vanilla={} shown={} mainHeight={} oldMainHeight={}", f,
         String.format(Locale.ROOT, "%.2f", ms(attackNs, now)), String.format(Locale.ROOT, "%.2f", ms(swingNs, now)),
         String.format(Locale.ROOT, "%.3f", vanilla), String.format(Locale.ROOT, "%.3f", shown), String.format(Locale.ROOT, "%.3f", mainHeight),
         String.format(Locale.ROOT, "%.3f", oldMainHeight));
      // over: the swing ran and came back to rest, or a tick after the attack vanilla holds no swing (none was started)
      Minecraft mc = Minecraft.getInstance();
      boolean vanillaIdle = mc.player == null || mc.player.getCurrentSwing() == null;
      if (shown == 0f && vanillaIdle && (firstMotionNs != 0L || now - attackNs > SwingClock.tickNs())) {
         end(firstMotionNs != 0L ? "rest" : "noMotion");
      }
   }

   private static void end(String why) {
      tracing = false;
      if (firstMotionNs == 0L) {
         noMotionTraces++;
      }
      Aeterna.LOG.info("[SWING][END] why={} frames={} firstMotionSinceAttackMs={} firstMotionSinceSwingMs={} firstShown={} maxStepPerFrame={}", why, traceFrames,
         String.format(Locale.ROOT, "%.2f", firstMotionNs == 0L ? -1.0 : ms(attackNs, firstMotionNs)),
         String.format(Locale.ROOT, "%.2f", firstMotionNs == 0L || swingNs == 0L ? -1.0 : ms(swingNs, firstMotionNs)),
         String.format(Locale.ROOT, "%.3f", firstMotionShown), String.format(Locale.ROOT, "%.3f", maxStep));
   }

   public static final String[] COUNTERS = {"traces", "frames", "swingsRefused", "noMotionTraces"};

   public static long[] counters() {
      return new long[] {traces, frames, swingsRefused, noMotionTraces};
   }
}
