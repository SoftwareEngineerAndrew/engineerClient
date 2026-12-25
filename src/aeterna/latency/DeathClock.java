package io.github.aeterna.latency;

import java.util.Locale;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.entity.state.LivingEntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;

/**
 * L06: the death tilt (and red death tint) start when a mob's health reaches 0, not on the next client tick. Vanilla counts
 * deathTime only in tickDeath (LivingEntity.baseTick), so the drawn deathTime (LivingEntityRenderer: deathTime + partial when
 * deathTime &gt; 0) stays 0 until the tick after the health sync, then starts at 1 (the tilt formula is 0 at 1, so no jump).
 * This anchors the health sync (LivingEntityDeathClockMixin) and draws max(vanilla, 1 + ticks since it): the same curve, earlier by
 * the rest of the tick. Removal stays on vanilla's/the server's timing. Visual only.
 */
public final class DeathClock {
   public static volatile boolean enabled = true;

   public static long anchored;
   public static long revived;
   public static long framesAhead;

   public interface Anchored {
      long aeterna$deathAnchorNs();

      void aeterna$clearDeathAnchor();
   }

   private DeathClock() {
   }

   /** The drawn deathTime: vanilla's, or the event clock's when it is ahead. */
   public static float deathTime(float vanilla, double ticksSinceAnchor) {
      return (float)Math.max(vanilla, 1.0 + ticksSinceAnchor);
   }

   // after every entity extract (LevelExtractorMixin, fresh and reused states)
   public static void onAfterExtract(Entity entity, EntityRenderState state) {
      if (!enabled || !(entity instanceof Anchored a) || !(state instanceof LivingEntityRenderState ls)) {
         return;
      }
      long anchor = a.aeterna$deathAnchorNs();
      if (anchor == 0L) {
         return;
      }
      if (!((LivingEntity)entity).isDeadOrDying()) {
         a.aeterna$clearDeathAnchor();
         return;
      }
      float v = deathTime(ls.deathTime, SwingClock.ticksSince(anchor));
      if (v > ls.deathTime) {
         ls.deathTime = v;
         ls.hasRedOverlay = true;
         framesAhead++;
      }
   }

   public static final String[] COUNTERS = {"anchored", "revived", "framesAhead"};

   public static long[] counters() {
      return new long[] {anchored, revived, framesAhead};
   }

   public static String toJson() {
      return "\"enabled\": " + enabled;
   }

   public static String line() {
      return String.format(Locale.ROOT, "Death %s anchored %d frames %d", enabled ? "on" : "off", anchored, framesAhead);
   }
}
