package io.github.aeterna;

import java.lang.ref.Reference;
import java.lang.reflect.*;
import java.util.*;
import java.util.function.Supplier;
import net.minecraft.client.gui.Font.PreparedText;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

public final class StateVerifier {
   public static boolean active = Boolean.getBoolean("aeterna.verify");
   public static long checked, wrong, late;
   public static final Map<String, Integer> wrongFields = new TreeMap<>(), checkedTypes = new TreeMap<>();
   private static final Set<String> SLOW_FIELDS = Set.of("nameTag", "nameTagAttachment", "scoreText", "lightCoords", "outlineColor", "isInvisibleToPlayer", "isDiscrete", "skin", "isSpectator", "isInWater");
   private static final Map<Class<?>, List<Field>> FIELDS = new IdentityHashMap<>();
   private static final ClassValue<Boolean> OWN_EQUALS = new ClassValue<>() {
      protected Boolean computeValue(Class<?> type) {
         try { return type.getMethod("equals", Object.class).getDeclaringClass() != Object.class; } catch (NoSuchMethodException e) { return false; }
      }
   };

   private StateVerifier() {}
   public static void reset() { late = wrong = checked = 0L; wrongFields.clear(); checkedTypes.clear(); }

   private static void recordMismatch(String key, String message) {
      wrong++; if (wrongFields.merge(key, 1, Integer::sum) == 1) Aeterna.LOG.warn(message);
   }

   static void checkVertices(String kind, boolean same, Supplier<String> detail) {
      checked++; checkedTypes.merge(kind, 1, Integer::sum);
      if (!same) recordMismatch(kind, "Verify: " + kind + " differ from a fresh build: " + detail.get());
   }

   static void checkText(PreparedText cached, PreparedText fresh) {
      checked++; checkedTypes.merge("name tag layout", 1, Integer::sum);
      if (!TextLayoutCache.contents(cached).equals(TextLayoutCache.contents(fresh))) recordMismatch("name tag layout", "Verify: kept layout of name tag differs from a fresh one");
   }

   static void check(Entity entity, EntityRenderState cached, EntityRenderState fresh) {
      checked++; String typeName = entity.getType().toShortString(); checkedTypes.merge(typeName, 1, Integer::sum);
      List<String> diffs = new ArrayList<>(); diff("", cached, fresh, diffs, 0, new IdentityHashMap<>());
      boolean isWrong = false, isLate = false;
      for (String path : diffs) {
         if (!SLOW_FIELDS.contains(path.substring(path.lastIndexOf('.') + 1)) && !path.startsWith(".nameTag")) {
            isWrong = true; String key = typeName + ": " + path.substring(1);
            if (wrongFields.merge(key, 1, Integer::sum) == 1) Aeterna.LOG.warn("Verify: reused state differs from a fresh one at {}", key);
         } else isLate = true;
      }
      if (isWrong) wrong++; else if (isLate) late++;
   }

   private static void diff(String path, @Nullable Object a, @Nullable Object b, List<String> out, int depth, Map<Object, Object> seen) {
      if (a == b || (a != null && seen.get(a) == b)) return;
      if (a == null || b == null || a.getClass() != b.getClass()) { out.add(path); return; }
      if (a instanceof Float x) { if ((!((Float)b).isNaN() || !path.contains("$")) && Float.compare(x, (Float)b) != 0 && x != (Float)b) out.add(path); return; }
      if (a instanceof Double x) { if (Double.compare(x, (Double)b) != 0 && x != (Double)b) out.add(path); return; }
      if (a instanceof ItemStack x) { if (!ItemStack.matches(x, (ItemStack)b)) out.add(path); return; }
      if (depth > 8) return;
      if (a instanceof Reference<?> x) { diff(path, x.get(), ((Reference<?>)b).get(), out, depth + 1, seen); return; }
      if (a.getClass().isArray()) {
         int len = Array.getLength(a);
         if (len != Array.getLength(b)) out.add(path); else for (int i = 0; i < len; i++) diff(path + "[" + i + "]", Array.get(a, i), Array.get(b, i), out, depth + 1, seen);
         return;
      }
      if (a instanceof List<?> x && b instanceof List<?> y) {
         if (x.size() != y.size()) out.add(path); else for (int i = 0; i < x.size(); i++) diff(path + "[" + i + "]", x.get(i), y.get(i), out, depth + 1, seen);
         return;
      }
      String cls = a.getClass().getName();
      if (!cls.startsWith("net.minecraft.client.renderer.") && (cls.startsWith("net.minecraft.") || a.getClass().isEnum() || a.getClass().isRecord() || OWN_EQUALS.get(a.getClass()) || a instanceof Entity || a instanceof Map || a instanceof Collection)) {
         if (!a.equals(b)) out.add(path);
         return;
      }
      seen.put(a, b);
      boolean itemState = a instanceof ItemStackRenderState;
      for (Field f : fields(a.getClass())) {
         try {
            Object x = f.get(a), y = f.get(b);
            if (itemState && f.getName().equals("layers")) {
               int active = activeLayers((ItemStackRenderState)a);
               if (active != activeLayers((ItemStackRenderState)b)) out.add(path + ".layers");
               else for (int i = 0; i < active; i++) diff(path + ".layers[" + i + "]", Array.get(x, i), Array.get(y, i), out, depth + 1, seen);
            } else diff(path + "." + f.getName(), x, y, out, depth + 1, seen);
         } catch (IllegalAccessException e) { out.add(path + "." + f.getName() + " (unreadable)"); }
      }
   }

   private static int activeLayers(ItemStackRenderState state) {
      try { for (Field f : fields(ItemStackRenderState.class)) if (f.getName().equals("activeLayerCount")) return f.getInt(state); } catch (IllegalAccessException ignored) {}
      return -1;
   }

   private static List<Field> fields(Class<?> type) {
      return FIELDS.computeIfAbsent(type, t -> {
         List<Field> list = new ArrayList<>();
         for (Class<?> c = t; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field f : c.getDeclaredFields()) {
               if (!Modifier.isStatic(f.getModifiers()) && !f.isSynthetic() && !Supplier.class.isAssignableFrom(f.getType())
                  && !RandomSource.class.isAssignableFrom(f.getType()) && !f.getType().getName().startsWith("net.fabricmc.") && !f.getName().startsWith("cached")) {
                  try { f.setAccessible(true); list.add(f); } catch (RuntimeException ignored) {}
               }
            }
         }
         return list;
      });
   }
}
