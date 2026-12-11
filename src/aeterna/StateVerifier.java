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
import java.util.TreeMap;
import java.util.function.Supplier;
import net.minecraft.client.gui.Font.PreparedText;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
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
   // differing fields owned by other mods' mixins (owner$field): bookkeeping, not vanilla output; counted, never "wrong"
   public static long modFieldDiffs;
   public static final Map<String, Integer> wrongFields = new TreeMap<>();
   public static final Map<String, Integer> checkedTypes = new TreeMap<>();
   // "type cause" -> lightCoords mismatches classified by RenderStateCache.lightVerifyMismatch (LV_NAMES)
   public static final Map<String, Integer> lightCauses = new TreeMap<>();
   private static final Map<Class<?>, List<Field>> FIELDS = new IdentityHashMap<>();
   private static final Map<Class<?>, List<Slot>> SLOTS = new IdentityHashMap<>();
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
      modFieldDiffs = 0L;
      wrong = 0L;
      checked = 0L;
      wrongFields.clear();
      checkedTypes.clear();
      lightCauses.clear();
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

      // Every state is re-extracted every frame: any differing vanilla field is wrong (there is no "late" class any more).
      for (String path : diffs) {
         if (path.indexOf('$') >= 0) {
            modFieldDiffs++;
            continue;
         }
         isWrong = true;
         String key = entity.getType().toShortString() + ": " + path.substring(1);
         if (wrongFields.merge(key, 1, Integer::sum) == 1) {
            Aeterna.LOG.warn("Verify: reused state differs from a fresh one at {}", key);
         }
      }

      if (isWrong) {
         wrong++;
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
                  elements(path, a, b, -1, false, out, depth, seen);
               } else if (a instanceof List<?>) {
                  elements(path, a, b, -1, false, out, depth, seen);
               } else if (!a.getClass().getName().startsWith("net.minecraft.")
                  && !hasOwnEquals(a.getClass())
                  && !(a instanceof Entity)
                  && !(a instanceof Map)
                  && !(a instanceof Collection)) {
                  walk(path, a, b, out, depth, seen);
               } else if (!a.getClass().getName().startsWith("net.minecraft.client.renderer.")) {
                  if (!a.equals(b)) {
                     out.add(path);
                  }
               } else {
                  walk(path, a, b, out, depth, seen);
               }
            }
         }
      }
   }

   // Every field of a and b (same class) by its StateOwnership mode, the bytecode-derived table StateKey uses: an owned value
   // (allocated by the state, refilled in place) is compared by content whatever its package (AnimationState, SkullModelBase$State,
   // DragonFlightHistory have no equals: identity made every reused/fresh pair "differ"); live = identity; excluded = skipped;
   // borrowed and unknown (another mod's field) = the value heuristic above.
   private static void walk(String path, Object a, Object b, List<String> out, int depth, Map<Object, Object> seen) {
      seen.put(a, b);
      for (Slot slot : slots(a.getClass())) {
         Field field = slot.field;
         String p = path + "." + field.getName();
         try {
            Object x = field.get(a);
            Object y = field.get(b);
            switch (slot.mode) {
               case StateOwnership.EXCLUDED -> {
               }
               case StateOwnership.LIVE -> {
                  if (x != y) {
                     out.add(p);
                  }
               }
               case StateOwnership.OWNED, StateOwnership.OWNED_DEEP -> {
                  int na = slot.bound == null ? -1 : slot.bound.getInt(a);
                  if (slot.bound != null && na != slot.bound.getInt(b)) {
                     out.add(p);
                  } else {
                     owned(p, x, y, na, slot.mode == StateOwnership.OWNED_DEEP, out, depth + 1, seen);
                  }
               }
               default -> diff(p, x, y, out, depth + 1, seen);
            }
         } catch (IllegalAccessException e) {
            out.add(p + " (unreadable)");
         }
      }
   }

   // content of an owned value: containers element-wise (first `bound` elements when the table names a live-length sibling),
   // a type with its own equals by it (joml Matrix4f ignores its properties cache), anything else field by field
   private static void owned(String path, @Nullable Object a, @Nullable Object b, int bound, boolean deep, List<String> out, int depth, Map<Object, Object> seen) {
      if (a == b) {
         return;
      }
      if (a == null || b == null || a.getClass() != b.getClass()) {
         out.add(path);
      } else if (depth > 8 || a instanceof Float || a instanceof Double || a instanceof ItemStack) {
         diff(path, a, b, out, depth, seen);
      } else if (a.getClass().isArray() || a instanceof List<?>) {
         elements(path, a, b, bound, deep, out, depth, seen);
      } else if (seen.get(a) == b) {
         return;
      } else if (hasOwnEquals(a.getClass())) {
         if (!a.equals(b)) {
            out.add(path);
         }
      } else {
         walk(path, a, b, out, depth, seen);
      }
   }

   private static void elements(String path, Object a, Object b, int bound, boolean deep, List<String> out, int depth, Map<Object, Object> seen) {
      boolean array = a.getClass().isArray();
      int la = array ? Array.getLength(a) : ((List<?>)a).size();
      int lb = array ? Array.getLength(b) : ((List<?>)b).size();
      if (bound >= 0) {
         if (bound > la || bound > lb) {
            out.add(path);
            return;
         }
         la = lb = bound;
      }
      if (la != lb) {
         out.add(path);
         return;
      }
      for (int i = 0; i < la; i++) {
         Object x = array ? Array.get(a, i) : ((List<?>)a).get(i);
         Object y = array ? Array.get(b, i) : ((List<?>)b).get(i);
         if (deep) {
            owned(path + "[" + i + "]", x, y, -1, false, out, depth + 1, seen);
         } else {
            diff(path + "[" + i + "]", x, y, out, depth + 1, seen);
         }
      }
   }

   private static boolean hasOwnEquals(Class<?> type) {
      return type.isEnum() || type.isRecord() || OWN_EQUALS.get(type);
   }

   private record Slot(Field field, byte mode, @Nullable Field bound) {
   }

   private static List<Slot> slots(Class<?> type) {
      return SLOTS.computeIfAbsent(type, t -> {
         List<Field> fields = fields(t);
         List<Slot> slots = new ArrayList<>(fields.size());
         for (Field f : fields) {
            String boundName = StateOwnership.bound(f);
            Field bound = null;
            if (boundName != null) {
               for (Field g : fields) {
                  if (g.getName().equals(boundName) && g.getType() == int.class) {
                     bound = g;
                  }
               }
            }
            slots.add(new Slot(f, f.getType().isPrimitive() ? StateOwnership.UNKNOWN : StateOwnership.mode(f), bound));
         }
         return slots;
      });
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
