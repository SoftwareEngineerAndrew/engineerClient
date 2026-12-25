package io.github.aeterna;

import java.lang.reflect.Method;
import java.util.Set;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ArmorStand;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Vanilla's inputs to an entity's packed light, as a change key, derived from the 26.3 bytecode (LightProbeKeyTest pins each step):
 * EntityRenderer.getPackedLightCoords(e, pt) (final) = LightCoordsUtil.pack(getBlockLightLevel(e, p), getSkyLightLevel(e, p)) with
 * p = BlockPos.containing(e.getLightProbePosition(pt)). Entity.getLightProbePosition = getEyePosition(pt) (final): lerp(pt, xo, getX()),
 * lerp(pt, yo, getY()) + getEyeHeight(), lerp(pt, zo, getZ()). ArmorStand overrides it for markers: the brightest block of the standing
 * box (getDimensionsMarker(false): baby or type dimensions) at position(), no partial tick.
 *
 * The probe reads xo/yo/zo, not the render position's xOld/yOld/zOld (state.x = lerp(pt, xOld, getX())): Entity.absSnapTo,
 * Shulker.setPos and LevelExtractor's tickCount == 0 fix each write only one of the two old positions, so a key built from the render
 * position can name another block than the one vanilla reads (the old RenderStateCache / hologram key did).
 *
 * The level light at p changes only where the client publishes it (LightSectionSwapMixin -> RenderStateCache.lightEpoch); fire and the reviewed renderer
 * overrides read tick / synced-data inputs (the callers' tick and data keys). Classes this derivation does not cover are never keyed.
 */
public final class LightProbeKey {
   private static final Logger LOG = LoggerFactory.getLogger("Aeterna/LightKey");

   // Renderers overriding getBlockLightLevel / getSkyLightLevel whose override reads only tick- or synced-data-driven inputs: a constant
   // 15, or GlowSquid's dark ticks (synced data, decremented in aiStep) with super's level. LightProbeKeyTest derives the set of
   // living-entity renderers declaring an override from the jar and pins each override's bytecode: a new or changed one fails there.
   static final Set<String> REVIEWED_LIGHT_LEVELS = Set.of(
      "net.minecraft.client.renderer.entity.AllayRenderer",
      "net.minecraft.client.renderer.entity.BlazeRenderer",
      "net.minecraft.client.renderer.entity.GlowSquidRenderer",
      "net.minecraft.client.renderer.entity.MagmaCubeRenderer",
      "net.minecraft.client.renderer.entity.VexRenderer",
      "net.minecraft.client.renderer.entity.WitherBossRenderer"
   );

   public static long unkeyableProbeClasses;
   public static long unkeyableRendererClasses;

   // the probe is vanilla's Entity.getLightProbePosition (eye block) or ArmorStand's (marker branch keyed by its position object)
   private static final ClassValue<Boolean> PROBE_KEYABLE = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         Class<?> owner;
         try {
            owner = type.getMethod("getLightProbePosition", float.class).getDeclaringClass();
         } catch (Throwable t) {
            owner = null;
         }
         boolean ok = owner == Entity.class || owner == ArmorStand.class;
         if (!ok) {
            unkeyableProbeClasses++;
            if (io.github.aeterna.Tunables.devLogging) {
               LOG.info("[EntityState][LightKey] kind=unkeyable class={} probeDeclaredBy={} -> light recomputed every frame", type.getName(),
                  owner == null ? "?" : owner.getName());
            }
         }
         return ok;
      }
   };

   // every getBlockLightLevel / getSkyLightLevel override between the renderer class and EntityRenderer is a reviewed one
   private static final ClassValue<Boolean> LEVELS_KEYABLE = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         String culprit = null;
         try {
            for (Class<?> c = type; c != null && c != EntityRenderer.class; c = c.getSuperclass()) {
               if (declaresLightLevels(c) && !REVIEWED_LIGHT_LEVELS.contains(c.getName())) {
                  culprit = c.getName();
                  break;
               }
            }
         } catch (Throwable t) {
            culprit = "unreadable:" + t;
         }
         if (culprit != null) {
            unkeyableRendererClasses++;
            if (io.github.aeterna.Tunables.devLogging) {
               LOG.info("[EntityState][LightKey] kind=unkeyable renderer={} override={} -> light recomputed every frame", type.getName(), culprit);
            }
         }
         return culprit == null;
      }
   };

   private LightProbeKey() {
   }

   static boolean declaresLightLevels(Class<?> c) {
      java.util.List<String> names = new java.util.ArrayList<>();
      for (Method m : c.getDeclaredMethods()) {
         names.add(m.getName());
      }
      return declaresLightLevelsIn(names);
   }

   /** The rule LightProbeKeyTest applies to the jar's method names and LEVELS_KEYABLE to the loaded class (one definition). */
   static boolean declaresLightLevelsIn(Iterable<String> methodNames) {
      for (String n : methodNames) {
         if (n.equals("getBlockLightLevel") || n.equals("getSkyLightLevel")) {
            return true;
         }
      }
      return false;
   }

   /** The entity's light can be change-keyed: its probe and its renderer's light levels are ones this class derives. */
   public static boolean keyable(Entity entity, @Nullable EntityRenderer<?, ?> renderer) {
      return renderer != null && PROBE_KEYABLE.get(entity.getClass()) && LEVELS_KEYABLE.get(renderer.getClass());
   }

   public static boolean levelsKeyable(@Nullable EntityRenderer<?, ?> renderer) {
      return renderer != null && LEVELS_KEYABLE.get(renderer.getClass());
   }

   /** = BlockPos.containing(entity.getEyePosition(pt)).asLong(), vanilla's arithmetic on vanilla's inputs, without the Vec3 / BlockPos. */
   public static long eyeBlock(Entity e, float pt) {
      double x = Mth.lerp((double)pt, e.xo, e.getX());
      double y = Mth.lerp((double)pt, e.yo, e.getY()) + (double)e.getEyeHeight();
      double z = Mth.lerp((double)pt, e.zo, e.getZ());
      return BlockPos.asLong(Mth.floor(x), Mth.floor(y), Mth.floor(z));
   }

   /** The pre-derivation key (render position = xOld lerp): forensics only, never a cache key. */
   public static long renderPositionBlock(Entity e, double stateX, double stateY, double stateZ) {
      return BlockPos.asLong(Mth.floor(stateX), Mth.floor(stateY + (double)e.getEyeHeight()), Mth.floor(stateZ));
   }

   /**
    * Identity half of the key: a marker armor stand's position object (Entity.setPosRaw replaces it on every move, so the same object
    * = the same standing box), else null. Compared with == by callers.
    */
   public static @Nullable Object probeObject(Entity e) {
      return e instanceof ArmorStand stand && stand.isMarker() ? stand.position() : null;
   }

   /**
    * Value half of the key: the eye block, or for a marker armor stand its box size class (isBaby: BABY_DIMENSIONS vs the type's).
    * A marker and a non-marker never compare equal: their probeObject differs (non-null vs null).
    */
   public static long probeKey(Entity e, float pt) {
      if (e instanceof ArmorStand stand && stand.isMarker()) {
         return stand.isBaby() ? 1L : 0L;
      }
      return eyeBlock(e, pt);
   }
}
