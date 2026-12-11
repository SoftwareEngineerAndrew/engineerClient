package io.github.aeterna.latency;

import io.github.aeterna.gui.HudVersions;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import net.minecraft.client.CameraType;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * L16: vanilla applies the perspective key (F5) only in Minecraft.handleKeybinds, inside the client tick, so a press in a frame
 * that runs no tick waits up to 50 ms (avg 25). With this on, every frame start runs the same step (javap 26.3 handleKeybinds
 * @0-83: per consumed click, cycle, setCameraType, checkEntityPostEffect when first-person-ness changes) under the tick's own
 * guard (no overlay, no screen) plus a player and level. A click is consumed once, by whichever comes first, so each press applies
 * exactly once. Camera type is client-only (picking uses the entity): no packet changes. Main thread only.
 *
 * <p>Both paths cycle through {@link #cycle}: EC Camera's "No Front Camera" skips the front view inside the cycle, so the front
 * view never shows for a frame, and vanilla's post-effect check sees the real transition (the tick-end force to first person it
 * replaces for F5 skipped that check).
 */
public final class FramePerspective {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");

   public static volatile boolean enabled = true;
   // EC Camera sets this (enabled && No Front Camera)
   public static volatile BooleanSupplier skipFront = () -> false;

   // presses applied at a frame start (each shown up to one tick sooner than vanilla)
   public static long frameApplied;
   // presses applied by vanilla's handleKeybinds (a tick came first, or this is off)
   public static long tickApplied;
   public static long frontSkipped;
   private static boolean failed;

   private FramePerspective() {
   }

   /** The cycle step of every F5 path: vanilla's cycle, then past the front view when EC Camera skips it. */
   public static CameraType cycle(CameraType cycled) {
      if (cycled == CameraType.THIRD_PERSON_FRONT && skipFront.getAsBoolean()) {
         frontSkipped++;
         return cycled.cycle();
      }
      return cycled;
   }

   // renderFrame start (MinecraftLatencyMixin)
   public static void beforeFrame(Minecraft mc) {
      if (!enabled || failed || mc.player == null || mc.level == null || mc.gui.overlay() != null || mc.gui.screen() != null) {
         return;
      }
      try {
         KeyMapping key = mc.options.keyTogglePerspective;
         boolean any = false;
         while (key.consumeClick()) {
            CameraType before = mc.options.getCameraType();
            mc.options.setCameraType(cycle(before.cycle()));
            boolean firstPerson = mc.options.getCameraType().isFirstPerson();
            if (before.isFirstPerson() != firstPerson) {
               mc.gameRenderer.checkEntityPostEffect(firstPerson ? mc.getCameraEntity() : null);
            }
            frameApplied++;
            any = true;
         }
         if (any) {
            // the retained HUD draws the crosshair in first person only: move its input epoch this frame
            HudVersions.inputHandled();
         }
      } catch (Throwable t) {
         failed = true;
         LOG.error("[LATENCY][FRAME_PERSPECTIVE][FAILED] off until restart; F5 stays on vanilla's tick", t);
      }
   }

   public static final String[] COUNTERS = {"frameApplied", "tickApplied", "frontSkipped"};

   public static long[] counters() {
      return new long[] {frameApplied, tickApplied, frontSkipped};
   }

   public static String toJson() {
      return "\"enabled\": " + enabled + ", \"failed\": " + failed;
   }

   public static String line() {
      return String.format(Locale.ROOT, "F5 %s frame %d tick %d skipFront %d%s", enabled ? "on" : "off", frameApplied, tickApplied, frontSkipped,
         failed ? " FAILED" : "");
   }
}
