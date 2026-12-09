package io.github.aeterna;

import java.lang.ref.Reference;
import java.lang.reflect.Array;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Collection;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;
import net.minecraft.client.gui.Font.PreparedText;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.RandomSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

public final class StateVerifier {
   public static boolean active = Boolean.getBoolean("aeterna.verify");
   // A/B (Render Engine > Visuals > Verifier Fresh States): the fresh side is extracted into a newly constructed state
   // (renderer.createRenderState() + extract + finalize = vanilla's createRenderState(Entity, float) minus its allocation call).
   // Off = dispatcher.extractEntity (old): with Polydium's entity state reuse installed its redirect hands back the state it
   // keeps on the entity, which is our cached state, so the check compared the state with itself and re-extracted our cache at
   // the verifier's partial tick (PolydiumProbe.verifierSelfCompares counts it).
   public static volatile boolean freshConstruct = true;
   public static long freshBuilt;
   public static long freshViaDispatcher;
   public static long checked;
   public static long wrong;
   public static long late;
   public static final Map<String, Integer> wrongFields = new TreeMap<>();
   public static final Map<String, Integer> checkedTypes = new TreeMap<>();
   private static final Set<String> SLOW_FIELDS = Set.of(
      "nameTag", "nameTagAttachment", "scoreText", "lightCoords", "outlineColor", "isInvisibleToPlayer", "isDiscrete", "skin", "isSpectator", "isInWater"
   );
   private static final Map<Class<?>, List<Field>> FIELDS = new IdentityHashMap<>();
   private static final ClassValue<Boolean> OWN_EQUALS = new ClassValue<Boolean>() {
      protected Boolean computeValue(Class<?> type) {
         try {
            return type.getMethod("equals", Object.class).getDeclaringClass() != Object.class;
         } catch (NoSuchMethodException e) {
            return false;
         }
      }
   };

   private StateVerifier() {
   }

   // The "fresh" side of a check: never the dispatcher's (possibly reused) state when freshConstruct is on.
   @SuppressWarnings({"unchecked", "rawtypes"})
   public static EntityRenderState fresh(EntityRenderDispatcher dispatcher, Entity entity, float partialTick) {
      if (!freshConstruct) {
         freshViaDispatcher++;
         return dispatcher.extractEntity(entity, partialTick);
      }
      EntityRenderer renderer = dispatcher.getRenderer(entity);
      EntityRenderState state = renderer.createRenderState();
      ((io.github.aeterna.mixin.EntityRendererInvoker)renderer).aeterna$extractRenderState(entity, state, partialTick);
      ((io.github.aeterna.mixin.EntityRendererInvoker)renderer).aeterna$finalizeRenderState(entity, state);
      freshBuilt++;
      return state;
   }

   public static void reset() {
      freshBuilt = 0L;
      freshViaDispatcher = 0L;
      late = 0L;
      wrong = 0L;
      checked = 0L;
      wrongFields.clear();
      checkedTypes.clear();
   }

   static void checkVertices(String kind, boolean same, Supplier<String> detail) {
      checked++;
      checkedTypes.merge(kind, 1, Integer::sum);
      if (!same) {
         wrong++;
         if (wrongFields.merge(kind, 1, Integer::sum) == 1) {
            Aeterna.LOG.warn("Verify: {} differ from a fresh build: {}", kind, detail.get());
         }
      }
   }

   static void checkText(PreparedText cached, PreparedText fresh) {
      checked++;
      checkedTypes.merge("name tag layout", 1, Integer::sum);
      if (!TextLayoutCache.contents(cached).equals(TextLayoutCache.contents(fresh))) {
         wrong++;
         if (wrongFields.merge("name tag layout", 1, Integer::sum) == 1) {
            Aeterna.LOG.warn("Verify: kept layout of name tag differs from a fresh one");
         }
      }
   }

   /** Every differing field path between two states (".field.sub"), the same reflective walk check() uses. Shadow / debug only. */
   public static List<String> diffPaths(EntityRenderState cached, EntityRenderState fresh) {
      List<String> diffs = new ArrayList<>();
      diff("", cached, fresh, diffs, 0, new IdentityHashMap<>());
      return diffs;
   }

   static void check(Entity entity, EntityRenderState cached, EntityRenderState fresh) {
      checked++;
      checkedTypes.merge(entity.getType().toShortString(), 1, Integer::sum);
      List<String> diffs = new ArrayList<>();
      diff("", cached, fresh, diffs, 0, new IdentityHashMap<>());
      boolean isWrong = false;
      boolean isLate = false;

      for (String path : diffs) {
         String field = path.substring(path.lastIndexOf(46) + 1);
         if (!SLOW_FIELDS.contains(field) && !path.startsWith(".nameTag")) {
            isWrong = true;
            String key = entity.getType().toShortString() + ": " + path.substring(1);
            if (wrongFields.merge(key, 1, Integer::sum) == 1) {
               Aeterna.LOG.warn("Verify: reused state differs from a fresh one at {}", key);
            }
         } else {
            isLate = true;
         }
      }

      if (isWrong) {
         wrong++;
      } else if (isLate) {
         late++;
      }
   }

   private static void diff(String path, @Nullable Object a, @Nullable Object b, List<String> out, int depth, Map<Object, Object> seen) {
      if (a != b) {
         if (a == null || seen.get(a) != b) {
            if (a == null || b == null || a.getClass() != b.getClass()) {
               out.add(path);
            } else if (a instanceof Float x) {
               if (!((Float)b).isNaN() || !path.contains("$")) {
                  if (Float.compare(x, (Float)b) != 0 && x != (Float)b) {
                     out.add(path);
                  }
               }
            } else if (a instanceof Double x) {
               if (Double.compare(x, (Double)b) != 0 && x != (Double)b) {
                  out.add(path);
               }
            } else if (a instanceof ItemStack x) {
               if (!ItemStack.matches(x, (ItemStack)b)) {
                  out.add(path);
               }
            } else if (depth <= 8) {
               if (a instanceof Reference<?> x) {
                  diff(path, x.get(), ((Reference)b).get(), out, depth + 1, seen);
               } else if (a.getClass().isArray()) {
                  int length = Array.getLength(a);
                  if (length != Array.getLength(b)) {
                     out.add(path);
                  } else {
                     for (int i = 0; i < length; i++) {
                        diff(path + "[" + i + "]", Array.get(a, i), Array.get(b, i), out, depth + 1, seen);
                     }
                  }
               } else if (a instanceof List<?> x) {
                  List<?> y = (List<?>)b;
                  if (x.size() != y.size()) {
                     out.add(path);
                  } else {
                     for (int i = 0; i < x.size(); i++) {
                        diff(path + "[" + i + "]", x.get(i), y.get(i), out, depth + 1, seen);
                     }
                  }
               } else if (!a.getClass().getName().startsWith("net.minecraft.")
                  && !hasOwnEquals(a.getClass())
                  && !(a instanceof Entity)
                  && !(a instanceof Map)
                  && !(a instanceof Collection)) {
                  seen.put(a, b);

                  for (Field field : fields(a.getClass())) {
                     try {
                        diff(path + "." + field.getName(), field.get(a), field.get(b), out, depth + 1, seen);
                     } catch (IllegalAccessException e) {
                        out.add(path + "." + field.getName() + " (unreadable)");
                     }
                  }
               } else if (!a.getClass().getName().startsWith("net.minecraft.client.renderer.")) {
                  if (!a.equals(b)) {
                     out.add(path);
                  }
               } else {
                  seen.put(a, b);
                  boolean itemState = a instanceof ItemStackRenderState;

                  for (Field field : fields(a.getClass())) {
                     try {
                        Object x = field.get(a);
                        Object y = field.get(b);
                        if (itemState && field.getName().equals("layers")) {
                           int active = activeLayers((ItemStackRenderState)a);
                           if (active != activeLayers((ItemStackRenderState)b)) {
                              out.add(path + ".layers");
                           } else {
                              for (int i = 0; i < active; i++) {
                                 diff(path + ".layers[" + i + "]", Array.get(x, i), Array.get(y, i), out, depth + 1, seen);
                              }
                           }
                        } else {
                           diff(path + "." + field.getName(), x, y, out, depth + 1, seen);
                        }
                     } catch (IllegalAccessException e) {
                        out.add(path + "." + field.getName() + " (unreadable)");
                     }
                  }
               }
            }
         }
      }
   }

   private static boolean hasOwnEquals(Class<?> type) {
      return type.isEnum() || type.isRecord() || OWN_EQUALS.get(type);
   }

   private static int activeLayers(ItemStackRenderState state) {
      try {
         for (Field field : fields(ItemStackRenderState.class)) {
            if (field.getName().equals("activeLayerCount")) {
               return field.getInt(state);
            }
         }
      } catch (IllegalAccessException var3) {
      }

      return -1;
   }

   private static List<Field> fields(Class<?> type) {
      return FIELDS.computeIfAbsent(
         type,
         t -> {
            List<Field> fields = new ArrayList<>();

            for (Class<?> c = (Class<?>)t; c != null && c != Object.class; c = c.getSuperclass()) {
               for (Field field : c.getDeclaredFields()) {
                  if (!Modifier.isStatic(field.getModifiers())
                     && !field.isSynthetic()
                     && !Supplier.class.isAssignableFrom(field.getType())
                     && !RandomSource.class.isAssignableFrom(field.getType())
                     && !field.getType().getName().startsWith("net.fabricmc.")
                     && !field.getName().startsWith("cached")
                     // mixin bookkeeping (pose versions, cache records) differs between a reused and a fresh state by design
                     && !field.getName().contains("aeterna$")) {
                     try {
                        field.setAccessible(true);
                        fields.add(field);
                     } catch (RuntimeException var8) {
                     }
                  }
               }
            }

            return fields;
         }
      );
   }
}
