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
