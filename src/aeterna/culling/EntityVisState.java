package io.github.aeterna.culling;

import io.github.aeterna.CacheHolder;
import io.github.aeterna.Tunables;
import net.minecraft.world.entity.Display;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Leashable;
import net.minecraft.world.entity.LightningBolt;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.monster.Guardian;
import net.minecraft.world.entity.monster.Shulker;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.FishingHook;
import net.minecraft.world.phys.AABB;

/**
 * Per-entity visibility inputs that only change on a tick or a position change, computed once and reused by every frame
 * until then: the tick-swept padded culling box, the structural "always let vanilla decide" flags, whether a frustum miss
 * may skip the entity, the dungeon tile span, and the culling keep-flags. Per frame only the frustum test, the tile-mask
 * bit test and the cheap per-frame flags (glowing, camera entity) remain.
 * Re-stamped when the game tick OR the entity position changes (a snap teleport mid-tick must not leave stale bounds).
 */
public final class EntityVisState {
   // Padding and fallback sizes: Tunables.vis* (Render Engine > Tuning, shown on the Entity States HUD).

   public static long refreshes;
   public static long reuses;

   long tick = Long.MIN_VALUE;
   double atX = Double.NaN;
   double atY = Double.NaN;
   double atZ = Double.NaN;
   boolean namedPad;

   public double minX;
   public double minY;
   public double minZ;
   public double maxX;
   public double maxY;
   public double maxZ;
   // Display / vehicle / oversized: vanilla decides.
   public boolean structuralFallback;
   // A frustum miss may skip vanilla (no NaN box, not a beam/line/leash entity whose rendering extends past its box).
   public boolean canFrustumSkip;
   public boolean isPlayer;
   // Dungeon tile span (TileRule.span) of the entity's block column, -1 = outside the dungeon grid.
   public int spanX = -1;
   public int spanZ = -1;
   public boolean keepTeammate;
   public boolean keepStarred;
   public boolean keepFlagsValid;

   public static EntityVisState of(Entity entity, CacheHolder holder, long tick, boolean customNameVisible) {
      EntityVisState s = holder.aeterna$visState();
      if (s == null) {
         s = new EntityVisState();
         holder.aeterna$setVisState(s);
      }
      double x = entity.getX();
      double y = entity.getY();
      double z = entity.getZ();
      if (s.tick == tick && s.atX == x && s.atY == y && s.atZ == z && s.namedPad == customNameVisible) {
         reuses++;
         return s;
      }
      refreshes++;
      s.tick = tick;
      s.atX = x;
      s.atY = y;
      s.atZ = z;
      s.namedPad = customNameVisible;
      s.isPlayer = entity instanceof Player;
      s.structuralFallback = entity instanceof Display
         || entity.isVehicle()
         || entity.getBbWidth() > Tunables.visFallbackWidth
         || entity.getBbHeight() > Tunables.visFallbackHeight;
      AABB bb = entity.getBoundingBox();
      double dx = entity.xo - x;
      double dy = entity.yo - y;
      double dz = entity.zo - z;
      double pad = Tunables.visPad;
      double yTopPad = s.isPlayer || customNameVisible ? Tunables.visTopPadNamed : pad;
      s.minX = (dx < 0.0 ? bb.minX + dx : bb.minX) - pad;
      s.minY = (dy < 0.0 ? bb.minY + dy : bb.minY) - pad;
      s.minZ = (dz < 0.0 ? bb.minZ + dz : bb.minZ) - pad;
      s.maxX = (dx > 0.0 ? bb.maxX + dx : bb.maxX) + pad;
      s.maxY = (dy > 0.0 ? bb.maxY + dy : bb.maxY) + yTopPad;
      s.maxZ = (dz > 0.0 ? bb.maxZ + dz : bb.maxZ) + pad;
      s.canFrustumSkip = !bb.hasNaN()
         && !(entity instanceof Guardian)
         && !(entity instanceof EndCrystal)
         && !(entity instanceof FishingHook)
         && !(entity instanceof LightningBolt)
         && !(entity instanceof Shulker)
         && !(entity instanceof Leashable leashable && leashable.isLeashed());
      s.spanX = com.engineerclient.culling.TileRule.INSTANCE.span(entity.getBlockX());
      s.spanZ = com.engineerclient.culling.TileRule.INSTANCE.span(entity.getBlockZ());
      s.keepFlagsValid = false;
      return s;
   }
}
