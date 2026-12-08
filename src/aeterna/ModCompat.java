package io.github.aeterna;

import java.lang.invoke.*;
import java.lang.reflect.Field;
import java.util.*;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.entity.*;
import org.jspecify.annotations.Nullable;

public final class ModCompat {
   private static final Set<String> FRAME_COUNTERS = Set.of("catharsis$drawCount");
   private static final boolean HAS_COUNTERS_MOD = FabricLoader.getInstance().isModLoaded("catharsis");
   public static final boolean HAS_OBE = FabricLoader.getInstance().isModLoaded("obe"), HAS_BBE = FabricLoader.getInstance().isModLoaded("bbe");
   public static final boolean HAS_BLOCK_ENTITY_MESHING_MOD = HAS_OBE || HAS_BBE;
   public static final boolean HAS_MORECULLING = FabricLoader.getInstance().isModLoaded("moreculling"), HAS_GNETUM = FabricLoader.getInstance().isModLoaded("gnetum");
   public static final boolean HAS_POLYDIUM_TEXT_CACHE = detectClass("polydium", "org.polyfrost.polydium.client.perf.PreparedTextCache");
   private static final ClassValue<Field[]> COUNTERS = new ClassValue<>() {
      @Override protected Field[] computeValue(Class<?> type) {
         List<Field> found = new ArrayList<>();
         for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) if (f.getType() == int.class && FRAME_COUNTERS.contains(f.getName())) {
               try { f.setAccessible(true); found.add(f); } catch (RuntimeException e) { Aeterna.LOG.warn("Can't reset {} on reused render states", f.getName(), e); }
            }
         }
         return found.toArray(new Field[0]);
      }
   };
   private static final @Nullable SubtleEffects SUBTLE_EFFECTS = SubtleEffects.find();
   private static final boolean ENABLED = HAS_COUNTERS_MOD || SUBTLE_EFFECTS != null;
   private static boolean loggedCountersError, loggedSodiumError, loggedObeError;
   private static @Nullable Object frameSodiumRenderer;

   private ModCompat() {}
   public static boolean shouldRetainSkullBlocks() { return Aeterna.retainSkullBlocks && !HAS_BBE && (!HAS_OBE || ObeCompat.IS_BAKED != null); }
   public static boolean shouldRetainSkullBlock(boolean retainConfig, boolean hasBbe, boolean hasObe, boolean bakedByObe) { return retainConfig && !hasBbe && (!hasObe || !bakedByObe); }
   public static boolean shouldRetainSkullBlock(SkullBlockEntity skull) { return Aeterna.retainSkullBlocks && !HAS_BBE && (!HAS_OBE || !isBakedByObe(skull)); }
   public static boolean shouldRetainItemFrames() { return !HAS_MORECULLING; }

   public static boolean isBakedByObe(BlockEntity blockEntity) {
      if (!HAS_OBE) return false;
      if (ObeCompat.IS_BAKED == null) return true;
      try { return (boolean)ObeCompat.IS_BAKED.invokeExact(blockEntity); }
      catch (Throwable t) {
         if (!loggedObeError) { loggedObeError = true; Aeterna.LOG.warn("OBE RenderModeManager.isBaked check failed; treating skull as baked", t); }
         return true;
      }
   }

   private static boolean detectClass(String mod, String name) {
      if (!FabricLoader.getInstance().isModLoaded(mod)) return false;
      try { Class.forName(name, false, ModCompat.class.getClassLoader()); return true; } catch (ClassNotFoundException ignored) { return false; }
   }

   public static void beginVisibilityFrame() {
      if (SodiumCompat.INSTANCE_NULLABLE == null) { frameSodiumRenderer = null; return; }
      try { frameSodiumRenderer = SodiumCompat.INSTANCE_NULLABLE.invokeExact(); }
      catch (Throwable t) { frameSodiumRenderer = null; if (!loggedSodiumError) { loggedSodiumError = true; Aeterna.LOG.warn("Sodium instance lookup failed; treating boxes as visible", t); } }
   }

   public static boolean isBoxVisibleInSodium(double minX, double minY, double minZ, double maxX, double maxY, double maxZ) {
      Object wr = SodiumCompat.IS_BOX_VISIBLE != null ? frameSodiumRenderer : null;
      if (wr == null) return true;
      try { return (boolean)SodiumCompat.IS_BOX_VISIBLE.invokeExact(wr, minX, minY, minZ, maxX, maxY, maxZ); }
      catch (Throwable t) { if (!loggedSodiumError) { loggedSodiumError = true; Aeterna.LOG.warn("Sodium isBoxVisible check failed; treating boxes as visible", t); } return true; }
   }

   private static void logCounterError(String op, Field f, IllegalAccessException e) {
      if (!loggedCountersError) { loggedCountersError = true; Aeterna.LOG.warn("Failed to {} counter field {}", op, f.getName(), e); }
   }

   static void startFrame(Entity entity, EntityRenderState state, float partialTick) {
      if (!ENABLED) return;
      if (SUBTLE_EFFECTS != null && entity instanceof AbstractClientPlayer player) SUBTLE_EFFECTS.refresh(player, state, partialTick);
      if (HAS_COUNTERS_MOD) for (Field f : COUNTERS.get(state.getClass())) try { f.setInt(state, 0); } catch (IllegalAccessException e) { logCounterError("reset", f, e); }
   }

   static int @Nullable [] readCounters(EntityRenderState state) {
      if (!HAS_COUNTERS_MOD) return null;
      Field[] fields = COUNTERS.get(state.getClass());
      if (fields.length == 0) return null;
      int[] values = new int[fields.length];
      for (int i = 0; i < fields.length; i++) try { values[i] = fields[i].getInt(state); } catch (IllegalAccessException e) { logCounterError("read", fields[i], e); }
      return values;
   }

   static void writeCounters(EntityRenderState state, int @Nullable [] values) {
      if (values == null || !HAS_COUNTERS_MOD) return;
      Field[] fields = COUNTERS.get(state.getClass());
      for (int i = 0; i < fields.length && i < values.length; i++) try { fields[i].setInt(state, values[i]); } catch (IllegalAccessException e) { logCounterError("write", fields[i], e); }
   }

   private record SubtleEffects(Class<?> accessor, MethodHandle set, Object spin, Object health, Object sleeping) {
      static @Nullable SubtleEffects find() {
         if (!FabricLoader.getInstance().isModLoaded("subtle_effects")) return null;
         try {
            Class<?> acc = Class.forName("einstein.subtle_effects.util.RenderStateAttachmentAccessor");
            Class<?> key = Class.forName("einstein.subtle_effects.util.RenderStateAttachmentAccessor$Key");
            Class<?> keys = Class.forName("einstein.subtle_effects.init.ModRenderStateAttachmentKeys");
            MethodHandle set = MethodHandles.publicLookup().findVirtual(acc, "subtleEffects$set", MethodType.methodType(void.class, key, Object.class))
               .asType(MethodType.methodType(void.class, EntityRenderState.class, Object.class, Object.class));
            return new SubtleEffects(acc, set, keys.getField("SOLAR_SYSTEM_SPIN").get(null), keys.getField("HEALTH_PERCENTAGE").get(null), keys.getField("IS_SLEEPING").get(null));
         } catch (ReflectiveOperationException | RuntimeException e) { Aeterna.LOG.warn("Subtle Effects is loaded but its render state values weren't found; reused players may show old ones", e); return null; }
      }
      void refresh(AbstractClientPlayer p, EntityRenderState s, float pt) {
         if (!accessor.isInstance(s)) return;
         try { set.invokeExact(s, spin, (Object)((p.tickCount + pt) / 20.0F)); set.invokeExact(s, health, (Object)(p.getHealth() / p.getMaxHealth())); set.invokeExact(s, sleeping, (Object)p.isSleeping()); }
         catch (Throwable e) { throw new RuntimeException(e); }
      }
   }

   private static final class SodiumCompat {
      static final @Nullable MethodHandle INSTANCE_NULLABLE, IS_BOX_VISIBLE;
      static {
         MethodHandle inst = null, boxVis = null;
         if (FabricLoader.getInstance().isModLoaded("sodium")) {
            try {
               Class<?> swr = Class.forName("net.caffeinemc.mods.sodium.client.render.SodiumWorldRenderer"); var l = MethodHandles.publicLookup();
               inst = l.findStatic(swr, "instanceNullable", MethodType.methodType(swr)).asType(MethodType.methodType(Object.class));
               boxVis = l.findVirtual(swr, "isBoxVisible", MethodType.methodType(boolean.class, double.class, double.class, double.class, double.class, double.class, double.class))
                  .asType(MethodType.methodType(boolean.class, Object.class, double.class, double.class, double.class, double.class, double.class, double.class));
            } catch (Throwable t) { inst = boxVis = null; Aeterna.LOG.warn("Sodium detected but SodiumWorldRenderer.isBoxVisible could not be bound", t); }
         }
         INSTANCE_NULLABLE = inst; IS_BOX_VISIBLE = boxVis;
      }
   }

   private static final class ObeCompat {
      static final @Nullable MethodHandle IS_BAKED;
      static {
         MethodHandle m = null;
         if (HAS_OBE) try { m = MethodHandles.publicLookup().findStatic(Class.forName("fr.madu59.obe.client.renderer.misc.RenderModeManager"), "isBaked", MethodType.methodType(boolean.class, BlockEntity.class)); }
         catch (Throwable t) { Aeterna.LOG.warn("OBE detected but RenderModeManager.isBaked(BlockEntity) could not be bound", t); }
         IS_BAKED = m;
      }
   }
}
