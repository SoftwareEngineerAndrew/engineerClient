package io.github.aeterna;

/**
 * P10: Entity.isInvisibleTo(player) (26.3 javap) = spectator ? false : (same team that sees friendly invisibles ? false : isInvisible()).
 * Every branch other than the last returns false, so when isInvisible() is false the answer is false without the two team lookups
 * (getTeam has no side effects). LivingEntityRenderer asks it per living entity per frame (extractRenderState @479, shouldShowName
 * @37); no entity overrides it and no installed mod hooks it (test-pinned).
 */
public final class InvisibleFirst {
   public static volatile boolean enabled = true;
   public static long shortCircuits;
   public static long fullChecks;

   private InvisibleFirst() {
   }

   public static final String[] COUNTERS = {"shortCircuits", "fullChecks"};

   public static long[] counters() {
      return new long[] {shortCircuits, fullChecks};
   }
}
