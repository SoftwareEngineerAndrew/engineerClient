package io.github.aeterna.culling;

import io.github.aeterna.CacheHolder;
import io.github.aeterna.Aeterna;
import java.util.Optional;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import org.jspecify.annotations.Nullable;

// per client tick 1-ray voxel LOS for nametags (Instant Hide). Starred + LOS cached on CacheHolder (the Entity): retained/hologram/moving paths share it
public final class NameTagVisibility {
   public static final int NAMETAG_HIDDEN = 0;
   public static final int NAMETAG_PARTIAL = 1;
   public static final int NAMETAG_VISIBLE = 2;

   // Ray constants live in io.github.aeterna.Tunables (nametag*, body*): guessed values, tunable from Render Engine > Tuning.
   private static final Optional<Boolean> FOUND_STAR = Optional.of(Boolean.TRUE);

   // Per-render-state LOS (EntityRendererNameDisplayMixin.markFreshState, LevelExtractorMixin dummy states) is only read by
   // the Instant Hide nametag cull, which needs Render Engine on: computed at the source only when it will be read.
   // A/B: Hook Engine > Nametag Rays Only When Read (false = computed for every named entity, old). Render thread.
   public static volatile boolean losOnlyWhenRead = true;
   public static long stateLosComputed;
   public static long stateLosSkipped;

   private NameTagVisibility() {
   }

   static double minCullDistSq() {
      double d = io.github.aeterna.Tunables.nametagMinCullDist;
      return d * d;
   }

   // whether the render-state nametag flags (SubmitHolder nametagVisible/partial) will be read this frame
   public static boolean renderStateLosRead() {
      return !losOnlyWhenRead || (Aeterna.enabled && Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT);
   }

   public static boolean isStarredName(@Nullable Component name) {
      return name != null && name.visit(s -> s.indexOf('\u272f') >= 0 ? FOUND_STAR : Optional.empty()).isPresent();
   }

   // INVARIANT: Hypixel mob starred (✯) or not at spawn, never changes; DATA_CUSTOM_NAME updates = HP text.
   // don't invalidate aeterna$starredKnown on name update, else rescan every damage tick
   public static boolean isStarredEntity(Entity entity, @Nullable Component name) {
      if (!(entity instanceof CacheHolder holder)) {
         return isStarredName(name);
      }
      if (holder.aeterna$starredKnown()) {
         return holder.aeterna$starred();
      }
      if (name == null) {
         return false;
      }
      boolean starred = isStarredName(name);
      holder.aeterna$setStarred(starred);
      return starred;
   }

   public static boolean isEntityNametagVisible(Entity entity, @Nullable Component name) {
      return isEntityNametagVisible(entity, name, Aeterna.alwaysShowStarredThroughWalls && isStarredEntity(entity, name));
   }

   public static boolean isEntityNametagVisible(Entity entity, @Nullable Component name, boolean alreadyStarred) {
      return nametagState(entity, name, alreadyStarred) != NAMETAG_HIDDEN;
   }

   // default: 1 ray at tag centre. partialNametagOcclusion: centre blocked -> L/R edges, NAMETAG_PARTIAL = render depth-clipped (seeThrough=false)
   public static int nametagState(Entity entity, @Nullable Component name, boolean alreadyStarred) {
      if (Aeterna.nametagWallMode != Aeterna.NAMETAG_WALL_INSTANT || alreadyStarred || SpatialVisibilityCache.isGlowingFast(entity)) {
         return NAMETAG_VISIBLE;
      }
      Minecraft mc = Minecraft.getInstance();
      ClientLevel level = mc.level;
      if (level == null) {
         return NAMETAG_VISIBLE;
      }
      boolean partialMode = Aeterna.partialNametagOcclusion;
      long tick = level.getGameTime();
      int modeFlag = partialMode ? 4 : 0;
      if (entity instanceof CacheHolder holder) {
         long prevTick = holder.aeterna$nametagLosTick();
         int packed = holder.aeterna$nametagLosState();
         if (prevTick == tick && (packed & 4) == modeFlag) {
            return packed & 3;
         }
         if (prevTick >= 0L
            && (packed & 4) == modeFlag
            && SpatialVisibilityCache.canDeferRoutineRaycast(
               SpatialVisibilityCache.isTickFrame(),
               SpatialVisibilityCache.remainingRaycastBudget(),
               tick - prevTick,
               true,
               SpatialVisibilityCache.cameraJumpedThisFrame()
            )) {
            return packed & 3;
         }
      }

      SpatialVisibilityCache.tryConsumeRaycastBudget();
      double tx = entity.getX();
      double ty = entity.getY();
      double tz = entity.getZ();
      float height = entity.getBbHeight();
      int result;
      if (hasLineOfSight(level, tx, ty, tz, height)) {
         result = NAMETAG_VISIBLE;
      } else if (partialMode && hasNametagEdgeLineOfSight(level, tx, ty + height + io.github.aeterna.Tunables.nametagLift, tz)) {
         result = NAMETAG_PARTIAL;
      } else {
         result = NAMETAG_HIDDEN;
      }

      if (entity instanceof CacheHolder holder) {
         holder.aeterna$setNametagLos(tick, result | modeFlag);
      }
      return result;
   }

   public static boolean hasLineOfSight(ClientLevel level, double tx, double ty, double tz, float height) {
      double cx = SpatialVisibilityCache.camX();
      double cy = SpatialVisibilityCache.camY();
      double cz = SpatialVisibilityCache.camZ();
      double dx = tx - cx;
      double dy = ty + height + io.github.aeterna.Tunables.nametagLift - cy;
      double dz = tz - cz;
      if (dx * dx + dy * dy + dz * dz < minCullDistSq()) {
         return true;
      }
      return isRayClear(level, cx, cy, cz, tx, ty + height + io.github.aeterna.Tunables.nametagLift, tz);
   }

   private static boolean hasNametagEdgeLineOfSight(ClientLevel level, double tx, double tagY, double tz) {
      double cx = SpatialVisibilityCache.camX();
      double cy = SpatialVisibilityCache.camY();
      double cz = SpatialVisibilityCache.camZ();
      double dx = tx - cx;
      double dz = tz - cz;
      double horizSq = dx * dx + dz * dz;
      if (horizSq <= 1.0E-6) {
         return true;
      }
      double invLen = 1.0 / Math.sqrt(horizSq);
      double px = -dz * invLen * io.github.aeterna.Tunables.nametagHalfWidth;
      double pz = dx * invLen * io.github.aeterna.Tunables.nametagHalfWidth;
      return isRayClear(level, cx, cy, cz, tx + px, tagY, tz + pz)
         || isRayClear(level, cx, cy, cz, tx - px, tagY, tz - pz);
   }

   // centre, then top/head (slabs/fences), then cam-relative L/R shoulders at chest height (pillars)
   public static boolean hasBodyLineOfSight(ClientLevel level, double tx, double ty, double tz, float width, float height) {
      double cx = SpatialVisibilityCache.camX();
      double cy = SpatialVisibilityCache.camY();
      double cz = SpatialVisibilityCache.camZ();
      double dx = tx - cx;
      double dy = ty + height * 0.5 - cy;
      double dz = tz - cz;
      double horizSq = dx * dx + dz * dz;
      if (horizSq + dy * dy < minCullDistSq()) {
         return true;
      }

      if (isRayClear(level, cx, cy, cz, tx, ty + height * 0.5, tz)) {
         return true;
      }
      if (isRayClear(level, cx, cy, cz, tx, ty + height * io.github.aeterna.Tunables.bodyHeadFrac, tz)) {
         return true;
      }
      if (horizSq > 1.0E-6) {
         double invLen = 1.0 / Math.sqrt(horizSq);
         double halfW = width * io.github.aeterna.Tunables.bodyHalfWidthFrac;
         double px = -dz * invLen * halfW;
         double pz = dx * invLen * halfW;
         double chestY = ty + height * io.github.aeterna.Tunables.bodyChestFrac;
         if (isRayClear(level, cx, cy, cz, tx + px, chestY, tz + pz)) {
            return true;
         }
         return isRayClear(level, cx, cy, cz, tx - px, chestY, tz - pz);
      }
      return false;
   }

   // Amanatides-Woo DDA; occluders = canOcclude && isSolidRender only
   static boolean isRayClear(ClientLevel level, double x0, double y0, double z0, double x1, double y1, double z1) {
      int bx = Mth.floor(x0);
      int by = Mth.floor(y0);
      int bz = Mth.floor(z0);
      int endX = Mth.floor(x1);
      int endY = Mth.floor(y1);
      int endZ = Mth.floor(z1);

      if (bx == endX && by == endY && bz == endZ) {
         return true;
      }

      double dx = x1 - x0;
      double dy = y1 - y0;
      double dz = z1 - z0;

      int stepX = dx > 0 ? 1 : (dx < 0 ? -1 : 0);
      int stepY = dy > 0 ? 1 : (dy < 0 ? -1 : 0);
      int stepZ = dz > 0 ? 1 : (dz < 0 ? -1 : 0);

      double tDeltaX = stepX == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dx);
      double tDeltaY = stepY == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dy);
      double tDeltaZ = stepZ == 0 ? Double.POSITIVE_INFINITY : Math.abs(1.0 / dz);

      double tMaxX = stepX == 0 ? Double.POSITIVE_INFINITY : ((stepX > 0 ? (bx + 1.0 - x0) : (x0 - bx)) * tDeltaX);
      double tMaxY = stepY == 0 ? Double.POSITIVE_INFINITY : ((stepY > 0 ? (by + 1.0 - y0) : (y0 - by)) * tDeltaY);
      double tMaxZ = stepZ == 0 ? Double.POSITIVE_INFINITY : ((stepZ > 0 ? (bz + 1.0 - z0) : (z0 - bz)) * tDeltaZ);

      ClientChunkCache chunkSource = level.getChunkSource();
      int minSectionY = level.getMinSectionY();
      int cachedChunkX = Integer.MIN_VALUE;
      int cachedChunkZ = Integer.MIN_VALUE;
      int cachedSectionY = Integer.MIN_VALUE;
      LevelChunkSection[] cachedSections = null;
      boolean cachedSectionAir = true;
      PalettedContainer<BlockState> cachedStates = null;

      for (int i = 0, steps = io.github.aeterna.Tunables.nametagMaxSteps; i < steps; i++) {
         if (tMaxX < tMaxY) {
            if (tMaxX < tMaxZ) {
               bx += stepX;
               tMaxX += tDeltaX;
            } else {
               bz += stepZ;
               tMaxZ += tDeltaZ;
            }
         } else if (tMaxY < tMaxZ) {
            by += stepY;
            tMaxY += tDeltaY;
         } else {
            bz += stepZ;
            tMaxZ += tDeltaZ;
         }

         if (bx == endX && by == endY && bz == endZ) {
            return true;
         }

         int cx = bx >> 4;
         int cz = bz >> 4;
         if (cx != cachedChunkX || cz != cachedChunkZ) {
            cachedChunkX = cx;
            cachedChunkZ = cz;
            LevelChunk chunk = chunkSource.getChunk(cx, cz, ChunkStatus.FULL, false);
            cachedSections = chunk != null ? chunk.getSections() : null;
            cachedSectionY = Integer.MIN_VALUE;
         }

         int sy = by >> 4;
         if (sy != cachedSectionY) {
            cachedSectionY = sy;
            int sIdx = sy - minSectionY;
            LevelChunkSection section = (cachedSections != null && sIdx >= 0 && sIdx < cachedSections.length)
               ? cachedSections[sIdx]
               : null;
            if (section == null || section.hasOnlyAir()) {
               cachedSectionAir = true;
               cachedStates = null;
            } else {
               cachedSectionAir = false;
               cachedStates = section.getStates();
            }
         }

         if (!cachedSectionAir) {
            // read PalettedContainer directly: AsyncParticles @WrapMethod on getBlockState allocs Object[3]+3 boxed ints/call
            BlockState state = cachedStates.get(bx & 15, by & 15, bz & 15);
            if (state.canOcclude() && state.isSolidRender()) {
               return false;
            }
         }
      }
      return true;
   }
}
