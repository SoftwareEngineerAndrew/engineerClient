package io.github.aeterna.culling;

import io.github.aeterna.CacheHolder;
import io.github.aeterna.Aeterna;
import io.github.aeterna.ModCompat;
import io.github.aeterna.SubmitHolder;
import java.util.Optional;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.PalettedContainer;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

// Wall name tag modes and the opt-in body rays. Hide mode draws tags depth-tested (like a sneaking player's tag): blocks in
// front cover exactly the hidden pixels, no rays, no delay. Starred flag cached on CacheHolder (the Entity).
public final class NameTagVisibility {
   public static final int NAMETAG_HIDDEN = 0;
   public static final int NAMETAG_PARTIAL = 1;
   public static final int NAMETAG_VISIBLE = 2;

   private static final Optional<Boolean> FOUND_STAR = Optional.of(Boolean.TRUE);

   // Render-state tag flags (FreshStateMark, LevelExtractorMixin dummy states) are only read by Hide mode, which needs
   // Render Engine on. A/B: Hook Engine > Nametag Rays Only When Read. Render thread.
   public static volatile boolean losOnlyWhenRead = true;
   public static long stateLosComputed;
   public static long stateLosSkipped;

   private NameTagVisibility() {
   }

   static double minCullDistSq() {
      double d = io.github.aeterna.Tunables.nametagMinCullDist;
      return d * d;
   }

   public static boolean renderStateLosRead() {
      return !losOnlyWhenRead || (Aeterna.enabled && Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT);
   }

   public static boolean isStarredName(@Nullable Component name) {
      return name != null && name.visit(s -> s.indexOf('\u272f') >= 0 ? FOUND_STAR : Optional.empty()).isPresent();
   }

   // Hypixel mob tags are starred (✯) or not from their first name on; later DATA_CUSTOM_NAME updates are HP text. Checked on
   // 3 recorder runs (163 starred entities). Not re-scanned on name updates (every damage tick); Shadow Verify re-checks it.
   public static boolean isStarredEntity(Entity entity, @Nullable Component name) {
      if (!(entity instanceof CacheHolder holder)) {
         return isStarredName(name);
      }
      if (holder.aeterna$starredKnown()) {
         boolean starred = holder.aeterna$starred();
         if (VisWave.shadow && name != null && isStarredName(name) != starred) {
            VisWave.inc(VisWave.STAR_MISMATCH);
            VisWave.log("STAR_LOCK", "id=" + entity.getId() + " type=" + entity.getType() + " locked=" + starred + " now=" + name.getString());
         }
         return starred;
      }
      if (name == null) {
         return false;
      }
      boolean starred = isStarredName(name);
      holder.aeterna$setStarred(starred);
      return starred;
   }

   public static boolean isEntityNametagVisible(Entity entity, @Nullable Component name) {
      return nametagState(entity, name, false) != NAMETAG_HIDDEN;
   }

   // VISIBLE = as vanilla (see-through unless discrete), PARTIAL = depth-tested. Never HIDDEN.
   public static int nametagState(Entity entity, @Nullable Component name, boolean alreadyStarred) {
      if (Aeterna.nametagWallMode != Aeterna.NAMETAG_WALL_INSTANT || alreadyStarred || SpatialVisibilityCache.isGlowingFast(entity)) {
         return NAMETAG_VISIBLE;
      }
      return NAMETAG_PARTIAL;
   }

   private static boolean hideModeApplies(EntityRenderState state) {
      return Aeterna.enabled
         && Aeterna.nametagWallMode == Aeterna.NAMETAG_WALL_INSTANT
         && state.nameTag != null
         && state.outlineColor == 0;
   }

   // isDiscrete as submitNameDisplay reads it (seeThrough = !isDiscrete), without mutating the possibly reused state.
   public static boolean submitDiscrete(EntityRenderState state, boolean discrete) {
      if (!hideModeApplies(state) || !(state instanceof SubmitHolder holder)) {
         return discrete;
      }
      return holder.aeterna$nametagPartial() || holder.aeterna$baseIsDiscrete();
   }

   public static boolean residentTagSeeThrough(Entity e, @Nullable Component starCheckName) {
      if (Aeterna.nametagWallMode != Aeterna.NAMETAG_WALL_INSTANT) {
         return true;
      }
      boolean starred = Aeterna.alwaysShowStarredThroughWalls && isStarredEntity(e, starCheckName);
      return nametagState(e, starCheckName, starred) != NAMETAG_PARTIAL;
   }

   // Conservative-ray scratch box (render thread): the drawn bounding box at pt grown by the held-item/limb margin.
   static double rMinX, rMinY, rMinZ, rMaxX, rMaxY, rMaxZ;

   /** Fills rMin/rMax: lerped box (armor stands: their drawn stand size, marker boxes are 0x0) + Tunables.wallRayMargin, not down. */
   static void conservativeBox(Entity entity, float pt) {
      AABB bb = entity.getBoundingBox();
      double x = entity.getX();
      double y = entity.getY();
      double z = entity.getZ();
      double ox = Mth.lerp(pt, entity.xOld, x) - x;
      double oy = Mth.lerp(pt, entity.yOld, y) - y;
      double oz = Mth.lerp(pt, entity.zOld, z) - z;
      double minX = bb.minX + ox;
      double minY = bb.minY + oy;
      double minZ = bb.minZ + oz;
      double maxX = bb.maxX + ox;
      double maxY = bb.maxY + oy;
      double maxZ = bb.maxZ + oz;
      if (entity instanceof ArmorStand stand) {
         boolean small = stand.isSmall();
         double halfW = ArmorStandHeights.width(small) * 0.5;
         double cx = x + ox;
         double cz = z + oz;
         minX = Math.min(minX, cx - halfW);
         maxX = Math.max(maxX, cx + halfW);
         minZ = Math.min(minZ, cz - halfW);
         maxZ = Math.max(maxZ, cz + halfW);
         maxY = Math.max(maxY, y + oy + ArmorStandHeights.visualHeight(small));
      }
      double m = io.github.aeterna.Tunables.wallRayMargin;
      rMinX = minX - m;
      rMinY = minY;
      rMinZ = minZ - m;
      rMaxX = maxX + m;
      rMaxY = maxY + m;
      rMaxZ = maxZ + m;
   }

   /** Visible unless every ray (centre + 8 corners of the conservative box) is blocked by meshed opaque blocks. */
   public static boolean hasConservativeBodyLineOfSight(ClientLevel level, Entity entity, float pt) {
      conservativeBox(entity, pt);
      double cx = SpatialVisibilityCache.camX();
      double cy = SpatialVisibilityCache.camY();
      double cz = SpatialVisibilityCache.camZ();
      // camera inside / next to the box: visible
      double nx = Math.max(rMinX, Math.min(cx, rMaxX)) - cx;
      double ny = Math.max(rMinY, Math.min(cy, rMaxY)) - cy;
      double nz = Math.max(rMinZ, Math.min(cz, rMaxZ)) - cz;
      if (nx * nx + ny * ny + nz * nz < minCullDistSq()) {
         return true;
      }
      double mx = (rMinX + rMaxX) * 0.5;
      double my = (rMinY + rMaxY) * 0.5;
      double mz = (rMinZ + rMaxZ) * 0.5;
      VisWave.inc(VisWave.RAYS_CAST);
      if (isRayClear(level, cx, cy, cz, mx, my, mz)) {
         return true;
      }
      for (int i = 0; i < 8; i++) {
         double px = (i & 1) == 0 ? rMinX : rMaxX;
         double py = (i & 2) == 0 ? rMinY : rMaxY;
         double pz = (i & 4) == 0 ? rMinZ : rMaxZ;
         VisWave.inc(VisWave.RAYS_CAST);
         if (isRayClear(level, cx, cy, cz, px, py, pz)) {
            return true;
         }
      }
      return false;
   }

   // Amanatides-Woo DDA; occluders = canOcclude && isSolidRender only, and only in sections Sodium has meshed (what is not
   // drawn hides nothing). Running out of steps = clear.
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
            } else if (!ModCompat.isSectionBuiltInSodium(cx, sy, cz)) {
               VisWave.inc(VisWave.RAY_UNMESHED_SECTIONS);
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
