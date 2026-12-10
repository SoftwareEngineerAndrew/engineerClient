package com.engineerclient.performance;

import java.lang.reflect.Field;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Measures the "immediate server block updates" promotion (ClientLevelMixin: a server-verified block change within
 * Aeterna.serverBlockUpdateRadius of the player, or of Zpew's camera, gets flag 8 = rebuild as important) against the rule that
 * actually decides: Sodium's RenderSectionManager.scheduleRebuild only honours it when the section CENTRE is within
 * NEARBY_REBUILD_DISTANCE of the CAMERA (javap, 0.9.4: 16 blocks, squared, read from Sodium here, never copied). Latency audit
 * bug 5: the radius is guessed and measured from other points, so some promotions do nothing and some sections Sodium would
 * rebuild at once are left to the async queue. Observation only: the flags returned are unchanged. Client thread (packet handling).
 * No Sodium classes are referenced, so this loads without Sodium.
 */
public final class ServerBlockPromotion {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna");
   public static long seen;
   public static long promotedPlayer;
   public static long promotedZpew;
   /** promoted, but Sodium won't treat it as important (centre too far from the camera): a promotion that does nothing */
   public static long promotedSodiumIgnores;
   /** not promoted, though Sodium would have rebuilt it at once: the async queue shows it a frame or more later */
   public static long sodiumNearNotPromoted;
   private static float sodiumNearSq = Float.NaN;

   private ServerBlockPromotion() {
   }

   public static void note(BlockPos pos, boolean promoted) {
      seen++;
      float near = sodiumNearSq();
      if (near < 0f) {
         return;
      }
      Vec3 cam = Minecraft.getInstance().gameRenderer.mainCamera().position();
      // Sodium's arithmetic: int centre (origin + 8) as float minus the camera as float
      float dx = (float)((pos.getX() & ~15) + 8) - (float)cam.x;
      float dy = (float)((pos.getY() & ~15) + 8) - (float)cam.y;
      float dz = (float)((pos.getZ() & ~15) + 8) - (float)cam.z;
      boolean honoured = dx * dx + dy * dy + dz * dz < near;
      if (promoted && !honoured) {
         promotedSodiumIgnores++;
      } else if (!promoted && honoured) {
         sodiumNearNotPromoted++;
      }
   }

   /** Sodium's squared important-rebuild distance, read once; -1 = Sodium absent or the field unreadable. */
   public static float sodiumNearSq() {
      float v = sodiumNearSq;
      if (v == v) {
         return v;
      }
      v = -1f;
      if (net.fabricmc.loader.api.FabricLoader.getInstance().isModLoaded("sodium")) {
         try {
            Field f = Class.forName("net.caffeinemc.mods.sodium.client.render.chunk.RenderSectionManager", true, ServerBlockPromotion.class.getClassLoader())
               .getDeclaredField("NEARBY_REBUILD_DISTANCE");
            f.setAccessible(true);
            v = f.getFloat(null);
         } catch (ReflectiveOperationException | RuntimeException e) {
            LOG.warn("[ChunkBuild][PROMOTION] Sodium's NEARBY_REBUILD_DISTANCE is unreadable, the mismatch is not measured: {}", e.toString());
         }
      }
      sodiumNearSq = v;
      LOG.info("[ChunkBuild][PROMOTION] sodiumNearSq={} ourRadius={} (from the player and Zpew's camera, guessed)", v,
         io.github.aeterna.Aeterna.serverBlockUpdateRadius);
      return v;
   }

   public static String describe() {
      float near = sodiumNearSq;
      return near == near && near >= 0f
         ? String.format(java.util.Locale.ROOT, "radius %d from player (guessed) vs Sodium %.0f centre-to-camera", io.github.aeterna.Aeterna.serverBlockUpdateRadius, Math.sqrt(near))
         : "radius " + io.github.aeterna.Aeterna.serverBlockUpdateRadius + " from player (guessed)";
   }
}
