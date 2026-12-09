package io.github.aeterna;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.RandomAccess;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

// Replay gate key: one slot per field of the state class (floats by bits, -0 folded), references hashed by content (render-side
// mutable objects walked, immutable values by identity, see computeWalked). Only distanceToCameraSq (read by extract code alone,
// pinned by EntityStateWaveTest) and aeterna$ fields are left out, so ageInTicks, light and name tags are all in the key.
// Slot layout: fields, TERMS submit terms (SubmitProfile), then the extra bits. Fields are read by a generated class per state class.
public final class StateKey {
   static final byte K_BOOL = 0;
   static final byte K_BYTE = 1;
   static final byte K_CHAR = 2;
   static final byte K_SHORT = 3;
   static final byte K_INT = 4;
   static final byte K_LONG = 5;
   static final byte K_FLOAT = 6;
   static final byte K_DOUBLE = 7;
   static final byte K_REF = 8;
   private static final long NULL_HASH = 0x9E3779B97F4A7C15L;
   private static final int MAX_DEPTH = 8;
   // bumped every compare: an object graph deeper than MAX_DEPTH hashes to it, so it never compares equal (conservative)
   private static long volatileToken;
   // compareAndStore result: only ageInTicks was read and it differed; every other slot is now stale (caller marks the key invalid)
   public static final int AGE_CHANGED = -3;
   // slots that differed in the last full compare (-1 after AGE_CHANGED)
   public static int lastDiffs;
   // last compare: every slot the submit reads (all but the excluded fields, plus the submit terms) matched a valid snapshot
   public static boolean submitSame;
   public static final int TERMS = 3;
   // compareAndStore exclusions: fields the submit provably doesn't read for this renderer + state (SubmitProfile)
   public static final int EX_AGE = 1;
   public static final int EX_WALK = 2;
   public static final int EX_WIGGLE = 4;
   // A/B for the generated readers (tests compare both); reflective = Field.get per slot
   static boolean generated = true;
   // reference values hashed to the never-equal token (graph deeper than MAX_DEPTH, unreadable, non-list collection)
   public static long volatileHashes;

   static final class Plan {
      final Field[] fields;
      final byte[] kinds;
      final String[] names;
      // per field: frames on which this field was the first one that differed (overlay / prof attribution)
      final long[] firstMiss;
      final int ageIndex;
      // per field: the EX_* bit that drops it from the submit compare (0 = always compared)
      final int[] exBits;
      final long[] scratch;
      final Reader reflective;
      final @Nullable Reader generatedReader;

      Plan(Class<?> type, Field[] fields, byte[] kinds, String[] names) {
         this.fields = fields;
         this.kinds = kinds;
         this.names = names;
         this.firstMiss = new long[fields.length];
         this.exBits = new int[fields.length];
         this.scratch = new long[fields.length];
         int age = -1;
         for (int i = 0; i < names.length; i++) {
            Class<?> owner = fields[i].getDeclaringClass();
            if (owner == net.minecraft.client.renderer.entity.state.EntityRenderState.class && names[i].equals("ageInTicks")) {
               age = i;
               this.exBits[i] = EX_AGE;
            } else if (owner == net.minecraft.client.renderer.entity.state.LivingEntityRenderState.class
               && (names[i].equals("walkAnimationPos") || names[i].equals("walkAnimationSpeed"))) {
               this.exBits[i] = EX_WALK;
            } else if (owner == net.minecraft.client.renderer.entity.state.ArmorStandRenderState.class && names[i].equals("wiggle")) {
               this.exBits[i] = EX_WIGGLE;
            }
         }
         this.ageIndex = age;
         this.reflective = new Reflective(this);
         this.generatedReader = ReaderGen.generate(type, fields, kinds);
      }

      Reader reader() {
         return generated && this.generatedReader != null ? this.generatedReader : this.reflective;
      }
   }

   // top-level slots / nested content hash of one class; generated (ReaderGen) or reflective, bit-identical results
   interface Reader {
      void read(Object o, long[] out) throws IllegalAccessException;

      long hash(Object o, int depth) throws IllegalAccessException;
   }

   private static final class Reflective implements Reader {
      private final Plan plan;

      Reflective(Plan plan) {
         this.plan = plan;
      }

      @Override
      public void read(Object o, long[] out) throws IllegalAccessException {
         Field[] f = this.plan.fields;
         for (int i = 0; i < f.length; i++) {
            out[i] = readSlow(f[i], this.plan.kinds[i], o, 0);
         }
      }

      @Override
      public long hash(Object o, int depth) throws IllegalAccessException {
         long h = mix(31L, System.identityHashCode(o.getClass()));
         Field[] f = this.plan.fields;
         for (int i = 0; i < f.length; i++) {
            h = mix(h, readSlow(f[i], this.plan.kinds[i], o, depth + 1));
         }
         return h;
      }
   }

   // top-level plans by state class (overlay / prof attribution across classes)
   private static final java.util.Map<Class<?>, Plan> TOP = new java.util.concurrent.ConcurrentHashMap<>();
   private static final ClassValue<Plan> PLANS = new ClassValue<>() {
      @Override
      protected Plan computeValue(Class<?> type) {
         Plan p = plan(type, true);
         if (p != null) {
            TOP.put(type, p);
         }
         return p;
      }
   };
   private static final ClassValue<Plan> NESTED = new ClassValue<>() {
      @Override
      protected Plan computeValue(Class<?> type) {
         return plan(type, false);
      }
   };

   private StateKey() {
   }

   static boolean excluded(Field field, boolean top) {
      String name = field.getName();
      return Modifier.isStatic(field.getModifiers())
         || field.isSynthetic()
         || name.contains("aeterna$")
         || (top && name.equals("distanceToCameraSq"));
   }

   private static Plan plan(Class<?> type, boolean top) {
      List<Field> fields = new ArrayList<>();
      List<Class<?>> chain = new ArrayList<>();
      for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
         chain.add(0, c);
      }
      for (Class<?> c : chain) {
         for (Field field : c.getDeclaredFields()) {
            if (excluded(field, top)) {
               continue;
            }
            try {
               field.setAccessible(true);
               fields.add(field);
            } catch (RuntimeException e) {
               Aeterna.LOG.warn("[ReplayGate][Plan] {}.{} unreadable ({}): states of this class are never replayed", c.getName(), field.getName(), e.toString());
               return null;
            }
         }
      }
      Field[] f = fields.toArray(new Field[0]);
      byte[] kinds = new byte[f.length];
      String[] names = new String[f.length];
      for (int i = 0; i < f.length; i++) {
         kinds[i] = kindOf(f[i].getType());
         names[i] = f[i].getName();
      }
      return new Plan(type, f, kinds, names);
   }

   static byte kindOf(Class<?> t) {
      if (t == boolean.class) return K_BOOL;
      if (t == byte.class) return K_BYTE;
      if (t == char.class) return K_CHAR;
      if (t == short.class) return K_SHORT;
      if (t == int.class) return K_INT;
      if (t == long.class) return K_LONG;
      if (t == float.class) return K_FLOAT;
      if (t == double.class) return K_DOUBLE;
      return K_REF;
   }

   /** Slots a state of this class needs (allocate once per entry). -1 = the class can't be keyed (never replayed). */
   public static int slots(Class<?> stateClass) {
      Plan p = PLANS.get(stateClass);
      return p == null ? -1 : p.fields.length + TERMS + 1;
   }

   static boolean hasGeneratedReader(Class<?> stateClass) {
      Plan p = PLANS.get(stateClass);
      return p != null && p.generatedReader != null;
   }

   /** Field names of a state class in slot order (tests / overlay). */
   public static String[] fieldNames(Class<?> stateClass) {
      Plan p = PLANS.get(stateClass);
      return p == null ? new String[0] : p.names.clone();
   }

   static long floatBits(float v) {
      return v == 0.0F ? 0L : Float.floatToIntBits(v);
   }

   static long doubleBits(double v) {
      return v == 0.0 ? 0L : Double.doubleToLongBits(v);
   }

   static long mix(long h, long v) {
      h ^= v + 0x9E3779B97F4A7C15L + (h << 6) + (h >>> 2);
      return h * 0xBF58476D1CE4E5B9L;
   }

   public static int compareAndStore(Object state, long[] snapshot, boolean valid, long extra) {
      return compareAndStore(state, snapshot, valid, extra, 0, 0L, 0L, 0L);
   }

   /**
    * Compares the state with the snapshot and stores this frame's values into it. extra = bits of non-vanilla inputs the submit
    * also reads (our name tag visibility), kept in the last slot. Returns -1 when every slot matched and the snapshot was valid,
    * the index of the first differing slot otherwise, AGE_CHANGED when only ageInTicks was compared, -2 if the class can't be
    * keyed. ex = EX_* fields the submit doesn't read; t0..t2 = what it reads of them instead (SubmitProfile.terms). submitSame is
    * set from the slots the submit reads. With ex = 0 the submit reads ageInTicks, so a moving age ends the compare early.
    */
   public static int compareAndStore(Object state, long[] snapshot, boolean valid, long extra, int ex, long t0, long t1, long t2) {
      submitSame = false;
      Plan p = PLANS.get(state.getClass());
      int n = p == null ? 0 : p.fields.length;
      if (p == null || snapshot.length != n + TERMS + 1) {
         return -2;
      }
      long[] v = p.scratch;
      try {
         if (ex == 0 && p.ageIndex >= 0) {
            // ageInTicks moves every frame while the game ticks: the state differs, and the rest of the walk is skipped. Checked even
            // when the snapshot is invalid, so an entity whose age keeps moving costs one read per frame, not a full walk every other.
            long age = readSlow(p.fields[p.ageIndex], K_FLOAT, state, 0);
            if (snapshot[p.ageIndex] != age) {
               snapshot[p.ageIndex] = age;
               lastDiffs = -1;
               return AGE_CHANGED;
            }
         }
         volatileToken++;
         p.reader().read(state, v);
      } catch (IllegalAccessException e) {
         return -2;
      }
      int[] exBits = p.exBits;
      int first = -1;
      int submitFirst = -1;
      int diffs = 0;
      for (int i = 0; i < n; i++) {
         if (snapshot[i] != v[i]) {
            snapshot[i] = v[i];
            diffs++;
            if (first == -1) {
               first = i;
            }
            if (submitFirst == -1 && (exBits[i] & ex) == 0) {
               submitFirst = i;
            }
         }
      }
      if (snapshot[n] != t0 || snapshot[n + 1] != t1 || snapshot[n + 2] != t2) {
         snapshot[n] = t0;
         snapshot[n + 1] = t1;
         snapshot[n + 2] = t2;
         if (submitFirst == -1) {
            submitFirst = n;
         }
      }
      int last = n + TERMS;
      if (snapshot[last] != extra) {
         snapshot[last] = extra;
         diffs++;
         if (first == -1) {
            first = last;
         }
         if (submitFirst == -1) {
            submitFirst = last;
         }
      }
      lastDiffs = diffs;
      submitSame = valid && submitFirst == -1;
      int miss = ex == 0 ? first : submitFirst;
      if (valid && miss >= 0 && miss < n) {
         p.firstMiss[miss]++;
      }
      return valid ? first : 0;
   }

   static long readSlow(Field field, int kind, Object o, int refDepth) throws IllegalAccessException {
      return switch (kind) {
         case K_BOOL -> field.getBoolean(o) ? 1L : 0L;
         case K_BYTE -> field.getByte(o);
         case K_CHAR -> field.getChar(o);
         case K_SHORT -> field.getShort(o);
         case K_INT -> field.getInt(o);
         case K_LONG -> field.getLong(o);
         case K_FLOAT -> floatBits(field.getFloat(o));
         case K_DOUBLE -> doubleBits(field.getDouble(o));
         default -> hash(field.get(o), refDepth);
      };
   }

   /** Content hash of a referenced value (see the class comment for the walk rules). */
   static long hash(@Nullable Object o, int depth) {
      if (o == null) {
         return NULL_HASH;
      }
      if (depth > MAX_DEPTH) {
         volatileHashes++;
         return volatileToken;
      }
      if (o instanceof Float x) {
         return floatBits(x);
      }
      if (o instanceof Double x) {
         return doubleBits(x);
      }
      if (o instanceof Number || o instanceof Boolean || o instanceof Character || o instanceof String) {
         return o.hashCode() * 0x632BE59BD9B4E019L + 1L;
      }
      if (o instanceof Enum<?>) {
         return System.identityHashCode(o);
      }
      if (o instanceof ItemStack stack) {
         // states hold private copies (vanilla copies on extract; the equipment wrap reuses the copy only when the live stack
         // still matches it), never mutated afterwards: identity + count is exact for them
         return mix(System.identityHashCode(stack), stack.getCount());
      }
      Class<?> type = o.getClass();
      if (type.isArray()) {
         return hashArray(o, depth);
      }
      if (o instanceof it.unimi.dsi.fastutil.ints.IntList list) {
         // primitive list (tint layers): get(i) would box
         long h = mix(19L, list.size());
         for (int i = 0, n = list.size(); i < n; i++) {
            h = mix(h, list.getInt(i));
         }
         return h;
      }
      if (o instanceof it.unimi.dsi.fastutil.floats.FloatList list) {
         long h = mix(23L, list.size());
         for (int i = 0, n = list.size(); i < n; i++) {
            h = mix(h, floatBits(list.getFloat(i)));
         }
         return h;
      }
      if (o instanceof java.util.Collection<?> || o instanceof java.util.Map<?, ?>) {
         if (!(o instanceof List<?>)) {
            // sets / maps: no allocation-free ordered walk; never equal (conservative)
            volatileHashes++;
            return volatileToken;
         }
      }
      if (o instanceof List<?> list) {
         long h = mix(17L, list.size());
         if (list instanceof RandomAccess) {
            for (int i = 0, n = list.size(); i < n; i++) {
               h = mix(h, hash(list.get(i), depth + 1));
            }
         } else {
            for (Object e : list) {
               h = mix(h, hash(e, depth + 1));
            }
         }
         return h;
      }
      if (walked(type)) {
         Plan p = NESTED.get(type);
         if (p == null) {
            volatileHashes++;
            return volatileToken;
         }
         try {
            return p.reader().hash(o, depth);
         } catch (IllegalAccessException e) {
            volatileHashes++;
            return volatileToken;
         }
      }
      return mix(41L, System.identityHashCode(o));
   }

   private static final ClassValue<Boolean> WALKED = new ClassValue<>() {
      @Override
      protected Boolean computeValue(Class<?> type) {
         return computeWalked(type);
      }
   };

   static boolean walked(Class<?> type) {
      return WALKED.get(type);
   }

   /**
    * Walked (content-hashed): records, render-side value objects (net.minecraft.client.renderer.*: item / layer render states),
    * joml matrices / vectors, Vec3, and any other class with a non-final instance field (a value vanilla may mutate in place,
    * e.g. AnimationState.copyFrom on extract). Identity: shared immutable values and singletons whose identity is exactly what the
    * submit reads (Components, models, baked resources, block states, entity types, Identifiers, lambdas, VoxelShapes: immutable
    * apart from their face memo), and classes whose every instance field is final. Identity is safe for a value that is never mutated after it is handed to a state (a change = a new
    * object = a miss); walking is what makes in-place mutation safe.
    */
   static boolean computeWalked(Class<?> type) {
      if (type.isRecord()) {
         return true;
      }
      if (type.isEnum() || type.isHidden() || type.isSynthetic()) {
         return false;
      }
      String name = type.getName();
      if (name.startsWith("net.minecraft.client.renderer.") || name.startsWith("org.joml.") || name.startsWith("net.minecraft.world.phys.Vec3")) {
         return true;
      }
      if (net.minecraft.network.chat.Component.class.isAssignableFrom(type)
         || net.minecraft.util.FormattedCharSequence.class.isAssignableFrom(type)
         || net.minecraft.network.chat.Style.class == type
         || net.minecraft.world.entity.Entity.class.isAssignableFrom(type)
         || name.startsWith("net.minecraft.client.model.")
         || name.startsWith("net.minecraft.client.resources.")
         || name.startsWith("net.minecraft.resources.")
         || name.startsWith("net.minecraft.world.level.")
         || net.minecraft.world.phys.shapes.VoxelShape.class.isAssignableFrom(type)
         || name.startsWith("net.minecraft.world.item.")
         || name.startsWith("net.minecraft.core.Holder")
         || name.startsWith("com.mojang.authlib.")
         || name.startsWith("java.")) {
         return false;
      }
      for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
         for (Field field : c.getDeclaredFields()) {
            int mod = field.getModifiers();
            if (!Modifier.isStatic(mod) && !Modifier.isFinal(mod) && !field.isSynthetic()) {
               return true;
            }
         }
      }
      return false;
   }

   private static long hashArray(Object a, int depth) {
      long h = 7L;
      if (a instanceof float[] x) {
         for (float v : x) h = mix(h, floatBits(v));
      } else if (a instanceof int[] x) {
         for (int v : x) h = mix(h, v);
      } else if (a instanceof long[] x) {
         for (long v : x) h = mix(h, v);
      } else if (a instanceof double[] x) {
         for (double v : x) h = mix(h, doubleBits(v));
      } else if (a instanceof boolean[] x) {
         for (boolean v : x) h = mix(h, v ? 1L : 0L);
      } else if (a instanceof byte[] x) {
         for (byte v : x) h = mix(h, v);
      } else if (a instanceof short[] x) {
         for (short v : x) h = mix(h, v);
      } else if (a instanceof char[] x) {
         for (char v : x) h = mix(h, v);
      } else {
         Object[] x = (Object[])a;
         h = mix(h, x.length);
         for (Object v : x) h = mix(h, hash(v, depth + 1));
      }
      return h;
   }

   /** "State.field:count" over every keyed state class: the fields that most often were the first to differ, top n. */
   public static String topMissesAll(int n) {
      List<String> names = new ArrayList<>();
      List<Long> counts = new ArrayList<>();
      for (java.util.Map.Entry<Class<?>, Plan> e : TOP.entrySet()) {
         Plan p = e.getValue();
         String cls = e.getKey().getSimpleName().replace("RenderState", "");
         for (int i = 0; i < p.firstMiss.length; i++) {
            if (p.firstMiss[i] > 0) {
               names.add(cls + "." + p.names[i]);
               counts.add(p.firstMiss[i]);
            }
         }
      }
      StringBuilder sb = new StringBuilder();
      for (int k = 0; k < n; k++) {
         int best = -1;
         for (int i = 0; i < counts.size(); i++) {
            if (counts.get(i) >= 0 && (best < 0 || counts.get(i) > counts.get(best))) {
               best = i;
            }
         }
         if (best < 0) {
            break;
         }
         if (sb.length() > 0) {
            sb.append(' ');
         }
         sb.append(names.get(best)).append(':').append(counts.get(best));
         counts.set(best, -1L);
      }
      return sb.length() == 0 ? "-" : sb.toString();
   }

   /** "field:count" of the fields that most often ended a replay (first differing field), top n, for the overlay / prof. */
   public static String topMisses(Class<?> stateClass, int n) {
      Plan p = PLANS.get(stateClass);
      if (p == null) {
         return "-";
      }
      StringBuilder sb = new StringBuilder();
      boolean[] used = new boolean[p.firstMiss.length];
      for (int k = 0; k < n; k++) {
         int best = -1;
         for (int i = 0; i < p.firstMiss.length; i++) {
            if (!used[i] && p.firstMiss[i] > 0 && (best < 0 || p.firstMiss[i] > p.firstMiss[best])) {
               best = i;
            }
         }
         if (best < 0) {
            break;
         }
         used[best] = true;
         if (sb.length() > 0) {
            sb.append(' ');
         }
         sb.append(p.names[best]).append(':').append(p.firstMiss[best]);
      }
      return sb.length() == 0 ? "-" : sb.toString();
   }
}
