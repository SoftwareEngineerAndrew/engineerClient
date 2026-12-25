package io.github.aeterna.latency;

import java.util.Locale;
import net.minecraft.client.Camera;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * L20: vanilla steps the camera's eye height (Camera.tick, called from GameRenderer.tick at Minecraft.tick offset 221) BEFORE
 * ClientLevel.tickEntities (offset 237), where the player's pose changes. The camera therefore eases toward the previous tick's
 * pose: every sneak / unsneak (and EC's Instant Sneak, a TAIL hook on Camera.tick) shows exactly one tick (50 ms) late.
 *
 * <p>With this on, GameRenderer.tick's Camera.tick call is deferred and run right after tickEntities in the same Minecraft.tick
 * (nothing runs between the two calls, javap 26.3: whenever GameRenderer.tick runs, tickEntities follows under the same
 * conditions). Same easing, same tick, current pose. Picture and sound listener only: picking uses the entity's own eye, no packet
 * changes. Main thread only.
 */
public final class SameTickCamera {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");

   public static volatile boolean enabled = true;

   public static long deferred;
   public static long ranAfterEntities;
   // a deferred call still pending when the next GameRenderer.tick came (tickEntities never followed): run late, counted
   public static long missed;
   // ticks where the eye-height target moved while deferred: each is a sneak/unsneak shown one tick sooner than vanilla
   public static long poseChangesSooner;

   private static @Nullable Camera pending;
   // the deferred step (Camera.tick); tests replace it, since Camera.tick needs a running client
   static java.util.function.Consumer<Camera> runner = Camera::tick;
   private static float targetBefore = Float.NaN;
   private static boolean missLogged;

   private SameTickCamera() {
   }

   // GameRenderer.tick's Camera.tick call. Returns true when the call is deferred (the caller skips it).
   public static boolean defer(Camera camera, float targetEyeHeight) {
      if (pending != null) {
         missed++;
         if (!missLogged) {
            missLogged = true;
            LOG.warn("[LATENCY][SAME_TICK_CAMERA][MISSED] a deferred Camera.tick had no tickEntities after it; ran it late");
         }
         runPending();
      }
      if (!enabled) {
         return false;
      }
      pending = camera;
      targetBefore = targetEyeHeight;
      deferred++;
      return true;
   }

   // right after ClientLevel.tickEntities in Minecraft.tick
   public static void afterEntities() {
      Camera c = pending;
      if (c == null) {
         return;
      }
      net.minecraft.world.entity.Entity e = c.entity();
      if (e != null && e.getEyeHeight() != targetBefore) {
         poseChangesSooner++;
      }
      ranAfterEntities++;
      runPending();
   }

   private static void runPending() {
      Camera c = pending;
      pending = null;
      if (c != null) {
         runner.accept(c);
      }
   }

   public static String line() {
      return String.format(Locale.ROOT, "same-tick camera %s deferred %d ran %d sooner %d missed %d",
         enabled ? "on" : "off", deferred, ranAfterEntities, poseChangesSooner, missed);
   }

   public static final String[] COUNTERS = {"deferred", "ranAfterEntities", "poseChangesSooner", "missed"};

   public static long[] counters() {
      return new long[] {deferred, ranAfterEntities, poseChangesSooner, missed};
   }

   public static String toJson() {
      return String.format(Locale.ROOT, "\"enabled\": %b", enabled);
   }
}
