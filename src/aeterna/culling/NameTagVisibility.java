package io.github.aeterna.culling;

import io.github.aeterna.*;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.*;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.*;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

// Per-client-tick 1-ray voxel LOS for nametags (Instant Hide). Starred + LOS cached on CacheHolder (Entity).
public final class NameTagVisibility {
   public static final int NAMETAG_HIDDEN = 0, NAMETAG_PARTIAL = 1, NAMETAG_VISIBLE = 2;
   private static final double MIN_CULL_DIST_SQ = 9.0;
   private static final Optional<Boolean> FOUND_STAR = Optional.of(Boolean.TRUE);

   private NameTagVisibility() {}

   public static boolean isStarredName(@Nullable Component name) {
      return name != null && name.visit(s -> s.indexOf('\u272f') >= 0 ? FOUND_STAR : Optional.empty()).isPresent();
   }

   // INVARIANT: Hypixel mob starred (✯) or not at spawn, never changes; DATA_CUSTOM_NAME updates = HP text.
   public static boolean isStarredEntity(Entity entity, @Nullable Component name) {
      if (!(entity instanceof CacheHolder holder)) return isStarredName(name);
      if (holder.aeterna$starredKnown()) return holder.aeterna$starred();
      if (name == null) return false;
      boolean starred = isStarredName(name); holder.aeterna$setStarred(starred);
      return starred;
   }

   public static boolean isEntityNametagVisible(Entity entity, @Nullable Component name) {
      return isEntityNametagVisible(entity, name, Aeterna.alwaysShowStarredThroughWalls && isStarredEntity(entity, name));
   }

   public static boolean isEntityNametagVisible(Entity entity, @Nullable Component name, boolean alreadyStarred) {
      return nametagState(entity, name, alreadyStarred) != NAMETAG_HIDDEN;
   }

   public static int nametagState(Entity entity, @Nullable Component name, boolean alreadyStarred) {
      if (Aeterna.nametagWallMode != Aeterna.NAMETAG_WALL_INSTANT || alreadyStarred || SpatialVisibilityCache.isGlowingFast(entity)) return NAMETAG_VISIBLE;
      ClientLevel level = Minecraft.getInstance().level;
      if (level == null) return NAMETAG_VISIBLE;
      boolean partialMode = Aeterna.partialNametagOcclusion; long tick = level.getGameTime(); int modeFlag = partialMode ? 4 : 0;
      if (entity instanceof CacheHolder holder) {
         long prevTick = holder.aeterna$nametagLosTick(); int packed = holder.aeterna$nametagLosState();
         if ((packed & 4) == modeFlag && (prevTick == tick || (prevTick >= 0L && SpatialVisibilityCache.canDeferRoutineRaycast(
               SpatialVisibilityCache.isTickFrame(), SpatialVisibilityCache.remainingRaycastBudget(),
               tick - prevTick, true, SpatialVisibilityCache.cameraJumpedThisFrame())))) return packed & 3;
      }
      SpatialVisibilityCache.tryConsumeRaycastBudget();
      double tx = entity.getX(), ty = entity.getY(), tz = entity.getZ(); float height = entity.getBbHeight();
      double cx = SpatialVisibilityCache.camX(), cy = SpatialVisibilityCache.camY(), cz = SpatialVisibilityCache.camZ();
      double dx = tx - cx, dz = tz - cz;
      int result = hasLineOfSight(level, tx, ty, tz, height) ? NAMETAG_VISIBLE
         : (partialMode && hasLateralClearRay(level, cx, cy, cz, tx, ty + height + 0.3, tz, dx, dz, dx * dx + dz * dz, 0.6)) ? NAMETAG_PARTIAL : NAMETAG_HIDDEN;
      if (entity instanceof CacheHolder holder) holder.aeterna$setNametagLos(tick, result | modeFlag);
      return result;
   }

   public static boolean hasLineOfSight(ClientLevel level, double tx, double ty, double tz, float height) {
      double cx = SpatialVisibilityCache.camX(), cy = SpatialVisibilityCache.camY(), cz = SpatialVisibilityCache.camZ();
      double dx = tx - cx, dy = ty + height + 0.3 - cy, dz = tz - cz;
      return dx * dx + dy * dy + dz * dz < MIN_CULL_DIST_SQ || isRayClear(level, cx, cy, cz, tx, ty + height + 0.3, tz);
   }

   private static boolean hasLateralClearRay(ClientLevel level, double cx, double cy, double cz,
      double tx, double targetY, double tz, double dx, double dz, double horizSq, double halfWidth) {
      if (horizSq <= 1.0E-6) return false;
      double invLen = halfWidth / Math.sqrt(horizSq), px = -dz * invLen, pz = dx * invLen;
      return isRayClear(level, cx, cy, cz, tx + px, targetY, tz + pz) || isRayClear(level, cx, cy, cz, tx - px, targetY, tz - pz);
   }

   // centre, then top/head (slabs/fences), then cam-relative L/R shoulders at chest height (pillars)
   public static boolean hasBodyLineOfSight(ClientLevel level, double tx, double ty, double tz, float width, float height) {
      double cx = SpatialVisibilityCache.camX(), cy = SpatialVisibilityCache.camY(), cz = SpatialVisibilityCache.camZ();
      double dx = tx - cx, dy = ty + height * 0.5 - cy, dz = tz - cz, horizSq = dx * dx + dz * dz;
      return horizSq + dy * dy < MIN_CULL_DIST_SQ || isRayClear(level, cx, cy, cz, tx, ty + height * 0.5, tz)
         || isRayClear(level, cx, cy, cz, tx, ty + height * 0.9, tz) || hasLateralClearRay(level, cx, cy, cz, tx, ty + height * 0.65, tz, dx, dz, horizSq, width * 0.45);
   }

   // Amanatides-Woo DDA; occluders = canOcclude && isSolidRender only
   static boolean isRayClear(ClientLevel level, double x0, double y0, double z0, double x1, double y1, double z1) {
      int bx = Mth.floor(x0), by = Mth.floor(y0), bz = Mth.floor(z0), endX = Mth.floor(x1), endY = Mth.floor(y1), endZ = Mth.floor(z1);
      if (bx == endX && by == endY && bz == endZ) return true;
      double dx = x1 - x0, dy = y1 - y0, dz = z1 - z0;
      int sX = Double.compare(dx, 0.0), sY = Double.compare(dy, 0.0), sZ = Double.compare(dz, 0.0);
      double tDX = sX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dx), tDY = sY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dy), tDZ = sZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dz);
      double tMX = sX == 0 ? Double.POSITIVE_INFINITY : ((sX > 0 ? (bx + 1.0 - x0) : (x0 - bx)) * tDX);
      double tMY = sY == 0 ? Double.POSITIVE_INFINITY : ((sY > 0 ? (by + 1.0 - y0) : (y0 - by)) * tDY);
      double tMZ = sZ == 0 ? Double.POSITIVE_INFINITY : ((sZ > 0 ? (bz + 1.0 - z0) : (z0 - bz)) * tDZ);

      ClientChunkCache chunkSource = level.getChunkSource();
      int minSY = level.getMinSectionY(), cCX = Integer.MIN_VALUE, cCZ = Integer.MIN_VALUE, cSY = Integer.MIN_VALUE;
      LevelChunkSection[] cSections = null; boolean cAir = true; PalettedContainer<BlockState> cStates = null;

      for (int i = 0; i < 128; i++) {
         if (tMX < tMY) { if (tMX < tMZ) { bx += sX; tMX += tDX; } else { bz += sZ; tMZ += tDZ; } }
         else if (tMY < tMZ) { by += sY; tMY += tDY; } else { bz += sZ; tMZ += tDZ; }
         if (bx == endX && by == endY && bz == endZ) return true;
         int cx = bx >> 4, cz = bz >> 4;
         if (cx != cCX || cz != cCZ) {
            cCX = cx; cCZ = cz; LevelChunk chunk = chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false);
            cSections = chunk != null ? chunk.getSections() : null; cSY = Integer.MIN_VALUE;
         }
         int sy = by >> 4;
         if (sy != cSY) {
            cSY = sy; int sIdx = sy - minSY;
            LevelChunkSection sec = (cSections != null && sIdx >= 0 && sIdx < cSections.length) ? cSections[sIdx] : null;
            cAir = sec == null || sec.hasOnlyAir(); cStates = cAir ? null : sec.getStates();
         }
         if (!cAir) {
            // read PalettedContainer directly: AsyncParticles @WrapMethod on getBlockState allocs Object[3]+3 boxed ints/call
            BlockState state = cStates.get(bx & 15, by & 15, bz & 15);
            if (state.canOcclude() && state.isSolidRender()) return false;
         }
      }
      return true;
   }
}
