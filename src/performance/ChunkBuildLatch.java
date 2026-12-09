package com.engineerclient.performance;

import java.util.ArrayList;
import net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer;
import net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager;
import net.caffeinemc.mods.sodium.mixin.core.render.world.EntityRendererAccessor;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.SectionPos;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;
import org.jspecify.annotations.Nullable;

// Sodium side of the late-latch for the LevelExtractor hooks (ChunkBuildLatchMixin), only reached while a latch is armed.
// Entities the visibility test dropped while armed are kept (with their test inputs) until the latch, which re-tests the ones
// whose test read a section the latch changed.
public final class ChunkBuildLatch {
   private ChunkBuildLatch() {}

   public static final ArrayList<Entity> CULLED = new ArrayList<>();
   private static float[] culledPartial = new float[64];
   public static @Nullable Frustum frustum;
   public static double camX;
   public static double camY;
   public static double camZ;
   public static long fadeMs;

   public static void recordCulled(Entity e, float partial, Frustum f, double x, double y, double z, long fade) {
      int i = CULLED.size();
      if (i == culledPartial.length) {
         culledPartial = java.util.Arrays.copyOf(culledPartial, i * 2);
      }
      CULLED.add(e);
      culledPartial[i] = partial;
      frustum = f;
      camX = x;
      camY = y;
      camZ = z;
      fadeMs = fade;
   }

   public static float partial(int i) {
      return culledPartial[i];
   }

   public static void clearCulled() {
      CULLED.clear();
      frustum = null;
   }

   // runs the current renderer's armed latch; the latch, or null when none ran
   public static @Nullable LatchAccess run(int site) {
      SodiumWorldRenderer r = SodiumWorldRenderer.instanceNullable();
      if (r == null || !((Object)r instanceof SodiumRendererAccess access)) {
         return null;
      }
      RenderSectionManager rsm = access.ec$renderSectionManager();
      if (!((Object)rsm instanceof LatchAccess latch) || !latch.ec$latchArmed()) {
         return null;
      }
      latch.ec$latch(access.ec$uniformBufferManager(), site);
      return latch;
   }

   // Does the entity's visibility test read a section the latch changed? Its block position's section (isSectionBuilt) and the
   // sections of Sodium's entity cull box grown by 0.5 block (SodiumWorldRenderer.isEntityVisible -> isBoxVisible).
   public static boolean touches(LatchAccess latch, Entity entity, float partialTicks) {
      BlockPos pos = entity.blockPosition();
      if (latch.ec$latchFlipped(SectionPos.asLong(SectionPos.blockToSectionCoord(pos.getX()), SectionPos.blockToSectionCoord(pos.getY()),
         SectionPos.blockToSectionCoord(pos.getZ())))) {
         return true;
      }
      EntityRenderer<?, ?> renderer = Minecraft.getInstance().getEntityRenderDispatcher().getRenderer(entity);
      if (!(renderer instanceof EntityRendererAccessor accessor)) {
         return true;
      }
      AABB bb = accessor.sodium$getBoundingBoxForCulling(entity, partialTicks);
      int minX = SectionPos.posToSectionCoord(bb.minX - 0.5);
      int minY = SectionPos.posToSectionCoord(bb.minY - 0.5);
      int minZ = SectionPos.posToSectionCoord(bb.minZ - 0.5);
      int maxX = SectionPos.posToSectionCoord(bb.maxX + 0.5);
      int maxY = SectionPos.posToSectionCoord(bb.maxY + 0.5);
      int maxZ = SectionPos.posToSectionCoord(bb.maxZ + 0.5);
      if ((long)(maxX - minX + 1) * (maxY - minY + 1) * (maxZ - minZ + 1) > 4096L) {
         return true;
      }
      for (int x = minX; x <= maxX; x++) {
         for (int z = minZ; z <= maxZ; z++) {
            for (int y = minY; y <= maxY; y++) {
               if (latch.ec$latchFlipped(SectionPos.asLong(x, y, z))) {
                  return true;
               }
            }
         }
      }
      return false;
   }
}
