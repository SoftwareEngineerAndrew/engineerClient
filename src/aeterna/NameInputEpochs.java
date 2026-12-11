package io.github.aeterna;

import java.util.concurrent.atomic.AtomicLong;

/**
 * P11: the exact change signals for RenderStateCache.readNameInputs (an entity's team, NAME_TAG_DISTANCE, BELOW_NAME_DISTANCE),
 * replacing the old (client tick, packets handled) key, which missed a change made outside a counted packet (a mod editing the
 * client scoreboard, a client-side attribute modifier) for up to a tick.
 * - team: Entity.getTeam = level.getScoreboard().getPlayersTeam(scoreboardName); the map it reads (teamsByPlayer) is written only by
 *   Scoreboard.addPlayerToTeam / removePlayerFromTeam(String, PlayerTeam) / removePlayerTeam (test-pinned), plus a new Scoreboard.
 *   Client scoreboards only (ServerScoreboard of an integrated server is skipped).
 * - attributes: every AttributeInstance value change goes through setDirty (test-pinned); any instance bumps (both sides: atomic).
 */
public final class NameInputEpochs {
   public static volatile long team = 1L;
   public static final AtomicLong ATTRIBUTES = new AtomicLong(1L);
   // audit 4: getTeam reads issued every frame for entities whose getTeam is overridden (not keyed by the team epoch)
   public static long liveTeamReads;

   // Is this class's getTeam Entity's own (the scoreboard lookup the team epoch covers)? Vanilla's one override is TamableAnimal
   // (own team, else a tame animal's root owner's team: follows the owner being loaded in the level); mods may add others.
   private static final ClassValue<Boolean> SCOREBOARD_TEAM = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         try {
            return type.getMethod("getTeam").getDeclaringClass() == net.minecraft.world.entity.Entity.class;
         } catch (NoSuchMethodException e) {
            return false;
         }
      }
   };

   public static boolean teamIsScoreboardOnly(Class<?> entityClass) {
      return SCOREBOARD_TEAM.get(entityClass);
   }

   private NameInputEpochs() {
   }

   /** Client thread (client scoreboard mutations only). */
   public static void teamChanged() {
      team++;
   }

   public static void attributeChanged() {
      ATTRIBUTES.incrementAndGet();
   }
}
