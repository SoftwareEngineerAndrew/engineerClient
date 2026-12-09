package io.github.aeterna;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SkullBlockEntity;
import org.jspecify.annotations.Nullable;

public final class ModCompat {
   private static final Set<String> FRAME_COUNTERS = Set.of("catharsis$drawCount");
   private static final boolean HAS_COUNTERS_MOD = FabricLoader.getInstance().isModLoaded("catharsis");
   public static final boolean HAS_OBE = FabricLoader.getInstance().isModLoaded("obe");
   public static final boolean HAS_BBE = FabricLoader.getInstance().isModLoaded("bbe");
   public static final boolean HAS_BLOCK_ENTITY_MESHING_MOD = HAS_OBE || HAS_BBE;
   public static final boolean HAS_MORECULLING = FabricLoader.getInstance().isModLoaded("moreculling");
   public static final boolean HAS_GNETUM = FabricLoader.getInstance().isModLoaded("gnetum");
   public static final boolean HAS_POLYDIUM_TEXT_CACHE = detectPolydiumTextCache();
   private static final ClassValue<Field[]> COUNTERS = new ClassValue<>() {
      @Override
      protected Field[] computeValue(Class<?> type) {
         List<Field> found = new ArrayList<>();

         for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
               if (field.getType() == int.class && ModCompat.FRAME_COUNTERS.contains(field.getName())) {
                  try {
                     field.setAccessible(true);
                     found.add(field);
                  } catch (RuntimeException e) {
                     Aeterna.LOG.warn("Can't reset {} on reused render states", field.getName(), e);
                  }
               }
            }
         }

         return found.toArray(new Field[0]);
      }
   };
   private static final ModCompat.@Nullable SubtleEffects SUBTLE_EFFECTS = ModCompat.SubtleEffects.find();
   private static final boolean ENABLED = HAS_COUNTERS_MOD || SUBTLE_EFFECTS != null;

   private ModCompat() {
   }

   public static boolean shouldRetainSkullBlocks() {
      return Aeterna.retainSkullBlocks && !HAS_BBE && (!HAS_OBE || ObeCompat.AVAILABLE);
   }

   public static boolean shouldRetainSkullBlock(boolean retainConfig, boolean hasBbe, boolean hasObe, boolean bakedByObe) {
      return retainConfig && !hasBbe && (!hasObe || !bakedByObe);
   }

   public static boolean shouldRetainSkullBlock(SkullBlockEntity skull) {
      if (!Aeterna.retainSkullBlocks || HAS_BBE) {
         return false;
      }
      if (!HAS_OBE) {
         return true;
      }
      return !isBakedByObe(skull);
   }

   public static boolean isBakedByObe(BlockEntity blockEntity) {
      if (!HAS_OBE) {
         return false;
      }
      if (!ObeCompat.AVAILABLE) {
         return true;
      }
      try {
         return (boolean)ObeCompat.IS_BAKED.invokeExact(blockEntity);
      } catch (Throwable t) {
         if (!loggedObeError) {
            loggedObeError = true;
            Aeterna.LOG.warn("OBE RenderModeManager.isBaked check failed; treating skull as baked", t);
         }
         return true;
      }
   }

   public static boolean shouldRetainItemFrames() {
      return !HAS_MORECULLING;
   }

   private static boolean detectPolydiumTextCache() {
      if (!FabricLoader.getInstance().isModLoaded("polydium")) {
         return false;
      }
      // a resource lookup: loading the class here could run before Polydium's own mixins are set up
      ClassLoader cl = ModCompat.class.getClassLoader();
      return cl != null && cl.getResource("org/polyfrost/polydium/client/perf/PreparedTextCache.class") != null;
   }

   private static boolean loggedCountersError;
   private static boolean loggedSodiumError;
   private static boolean loggedObeError;
   private static @Nullable Object frameSodiumRenderer;

   public static void beginVisibilityFrame() {
      if (!SodiumCompat.AVAILABLE) {
         frameSodiumRenderer = null;
         frameSodiumEntityCulling = false;
         return;
      }
      try {
         frameSodiumRenderer = SodiumCompat.INSTANCE_NULLABLE.invokeExact();
      } catch (Throwable t) {
         frameSodiumRenderer = null;
         if (!loggedSodiumError) {
            loggedSodiumError = true;
            Aeterna.LOG.warn("Sodium instance lookup failed; treating boxes as visible", t);
         }
      }
      frameSodiumEntityCulling = readSodiumEntityCulling(frameSodiumRenderer);
   }

   // ----- Visibility wave: Sodium's own entity-culling switch + section-built query (EntityCullPredicate, wall rays) -----
   private static boolean frameSodiumEntityCulling;
   private static boolean loggedSodiumFieldError;

   /** SodiumWorldRenderer.useEntityCulling as read this frame (false without Sodium: it never section-culls then). */
   public static boolean sodiumEntityCulling() {
      return frameSodiumEntityCulling;
   }

   public static boolean sodiumAvailable() {
      return SodiumCompat.AVAILABLE && frameSodiumRenderer != null;
   }

   /** isSectionBuiltInSodium gives a real answer this frame (Sodium present and its isSectionReady bound). */
   public static boolean sodiumSectionsReadable() {
      return frameSodiumRenderer != null && SodiumCompat.IS_SECTION_READY != null;
   }

   private static boolean readSodiumEntityCulling(@Nullable Object wr) {
      if (wr == null || SodiumCompat.USE_ENTITY_CULLING == null) {
         return false;
      }
      try {
         return (boolean)SodiumCompat.USE_ENTITY_CULLING.invokeExact(wr);
      } catch (Throwable t) {
         if (!loggedSodiumFieldError) {
            loggedSodiumFieldError = true;
            Aeterna.LOG.warn("[VIS][SODIUM] useEntityCulling unreadable; treating Sodium entity culling as off (never hides more than vanilla)", t);
         }
         return false;
      }
   }

   /** Sodium has a built (meshed) render section at these section coords. False without Sodium = "unknown, not meshed". */
   public static boolean isSectionBuiltInSodium(int sx, int sy, int sz) {
      Object wr = frameSodiumRenderer;
      if (wr == null || SodiumCompat.IS_SECTION_READY == null) {
         return false;
      }
      try {
         return (boolean)SodiumCompat.IS_SECTION_READY.invokeExact(wr, sx, sy, sz);
      } catch (Throwable t) {
         if (!loggedSodiumFieldError) {
            loggedSodiumFieldError = true;
            Aeterna.LOG.warn("[VIS][SODIUM] isSectionReady failed; treating sections as unmeshed", t);
         }
         return false;
      }
   }
   // ----- end visibility wave -----

   static void startFrame(Entity entity, EntityRenderState state, float partialTick) {
      if (!ENABLED) {
         return;
      }
      if (SUBTLE_EFFECTS != null && entity instanceof AbstractClientPlayer player) {
         SUBTLE_EFFECTS.refresh(player, state, partialTick);
      }

      if (HAS_COUNTERS_MOD) {
         Field[] fields = COUNTERS.get(state.getClass());
         for (int i = 0; i < fields.length; i++) {
            try {
               fields[i].setInt(state, 0);
            } catch (IllegalAccessException e) {
               if (!loggedCountersError) {
                  loggedCountersError = true;
                  Aeterna.LOG.warn("Failed to reset counter field {}", fields[i].getName(), e);
               }
            }
         }
      }
   }

   static int @Nullable [] readCounters(EntityRenderState state) {
      if (!HAS_COUNTERS_MOD) {
         return null;
      }

      Field[] fields = COUNTERS.get(state.getClass());
      if (fields.length == 0) {
         return null;
      }

      int[] values = new int[fields.length];
      for (int i = 0; i < fields.length; i++) {
         try {
            values[i] = fields[i].getInt(state);
         } catch (IllegalAccessException e) {
            if (!loggedCountersError) {
               loggedCountersError = true;
               Aeterna.LOG.warn("Failed to read counter field {}", fields[i].getName(), e);
            }
         }
      }

      return values;
   }

   static void writeCounters(EntityRenderState state, int @Nullable [] values) {
      if (values != null && HAS_COUNTERS_MOD) {
         Field[] fields = COUNTERS.get(state.getClass());
         for (int i = 0; i < fields.length && i < values.length; i++) {
            try {
               fields[i].setInt(state, values[i]);
            } catch (IllegalAccessException e) {
               if (!loggedCountersError) {
                  loggedCountersError = true;
                  Aeterna.LOG.warn("Failed to write counter field {}", fields[i].getName(), e);
               }
            }
         }
      }
   }

   private record SubtleEffects(Class<?> accessor, MethodHandle set, Object spin, Object health, Object sleeping) {
      static ModCompat.@Nullable SubtleEffects find() {
         if (!FabricLoader.getInstance().isModLoaded("subtle_effects")) {
            return null;
         }

         try {
            Class<?> accessor = Class.forName("einstein.subtle_effects.util.RenderStateAttachmentAccessor");
            Class<?> key = Class.forName("einstein.subtle_effects.util.RenderStateAttachmentAccessor$Key");
            Class<?> keys = Class.forName("einstein.subtle_effects.init.ModRenderStateAttachmentKeys");
            MethodHandle raw = MethodHandles.publicLookup().findVirtual(accessor, "subtleEffects$set", MethodType.methodType(void.class, key, Object.class));
            MethodHandle set = raw.asType(MethodType.methodType(void.class, EntityRenderState.class, Object.class, Object.class));
            return new ModCompat.SubtleEffects(
               accessor,
               set,
               keys.getField("SOLAR_SYSTEM_SPIN").get(null),
               keys.getField("HEALTH_PERCENTAGE").get(null),
               keys.getField("IS_SLEEPING").get(null)
            );
         } catch (ReflectiveOperationException | RuntimeException e) {
            Aeterna.LOG.warn("Subtle Effects is loaded but its render state values weren't found; reused players may show old ones", e);
            return null;
         }
      }

      void refresh(AbstractClientPlayer player, EntityRenderState state, float partialTick) {
         if (this.accessor.isInstance(state)) {
            try {
               this.set.invokeExact(state, this.spin, (Object)((player.tickCount + partialTick) / 20.0F));
               this.set.invokeExact(state, this.health, (Object)(player.getHealth() / player.getMaxHealth()));
               this.set.invokeExact(state, this.sleeping, (Object)player.isSleeping());
            } catch (Throwable e) {
               throw new RuntimeException(e);
            }
         }
      }
   }

   public static boolean isBoxVisibleInSodium(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
      if (!SodiumCompat.AVAILABLE) {
         return true;
      }
      Object wr = frameSodiumRenderer;
      if (wr == null) {
         return true;
      }
      try {
         return (boolean)SodiumCompat.IS_BOX_VISIBLE.invokeExact(wr, minX, minY, minZ, maxX, maxY, maxZ);
      } catch (Throwable t) {
         if (!loggedSodiumError) {
            loggedSodiumError = true;
            Aeterna.LOG.warn("Sodium isBoxVisible check failed; treating boxes as visible", t);
         }
         return true;
      }
   }

   private static final class SodiumCompat {
      static final @Nullable MethodHandle INSTANCE_NULLABLE;
      static final @Nullable MethodHandle IS_BOX_VISIBLE;
      static final @Nullable MethodHandle USE_ENTITY_CULLING;
      static final @Nullable MethodHandle IS_SECTION_READY;
      static final boolean AVAILABLE;

      static {
         MethodHandle inst = null;
         MethodHandle boxVis = null;
         MethodHandle useCull = null;
         MethodHandle sectionReady = null;
         boolean ok = false;
         if (FabricLoader.getInstance().isModLoaded("sodium")) {
            try {
               Class<?> swr = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer");
               MethodHandles.Lookup lookup = MethodHandles.publicLookup();
               inst = lookup.findStatic(swr, "instanceNullable", MethodType.methodType(swr))
                  .asType(MethodType.methodType(Object.class));
               boxVis = lookup.findVirtual(
                     swr,
                     "isBoxVisible",
                     MethodType.methodType(boolean.class, double.class, double.class, double.class, double.class, double.class, double.class)
                  )
                  .asType(MethodType.methodType(boolean.class, Object.class, double.class, double.class, double.class, double.class, double.class, double.class));
               ok = true;
               try {
                  useCull = MethodHandles.privateLookupIn(swr, MethodHandles.lookup())
                     .findGetter(swr, "useEntityCulling", boolean.class)
                     .asType(MethodType.methodType(boolean.class, Object.class));
                  sectionReady = lookup.findVirtual(swr, "isSectionReady", MethodType.methodType(boolean.class, int.class, int.class, int.class))
                     .asType(MethodType.methodType(boolean.class, Object.class, int.class, int.class, int.class));
               } catch (Throwable t) {
                  Aeterna.LOG.warn("[VIS][SODIUM] useEntityCulling / isSectionReady could not be bound (entity culling treated as off, sections as unmeshed)", t);
               }
            } catch (Throwable t) {
               Aeterna.LOG.warn("Sodium detected but SodiumWorldRenderer.isBoxVisible could not be bound", t);
            }
         }
         INSTANCE_NULLABLE = inst;
         IS_BOX_VISIBLE = boxVis;
         USE_ENTITY_CULLING = useCull;
         IS_SECTION_READY = sectionReady;
         AVAILABLE = ok;
      }
   }

   private static final class ObeCompat {
      static final @Nullable MethodHandle IS_BAKED;
      static final boolean AVAILABLE;

      static {
         MethodHandle isBaked = null;
         boolean ok = false;
         if (HAS_OBE) {
            try {
               Class<?> rmm = Class.forName("fr.madu59.obe.client.renderer.misc.RenderModeManager");
               MethodHandles.Lookup lookup = MethodHandles.publicLookup();
               isBaked = lookup.findStatic(rmm, "isBaked", MethodType.methodType(boolean.class, BlockEntity.class));
               ok = true;
            } catch (Throwable t) {
               Aeterna.LOG.warn("OBE detected but RenderModeManager.isBaked(BlockEntity) could not be bound", t);
            }
         }
         IS_BAKED = isBaked;
         AVAILABLE = ok;
      }
   }
}
