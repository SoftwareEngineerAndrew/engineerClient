package io.github.aeterna;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import java.util.RandomAccess;
import net.minecraft.world.item.ItemStack;
import org.jspecify.annotations.Nullable;

// Replay gate key: one slot per field of the state class (floats by bits, -0 folded). A reference is hashed by who owns it
// (StateOwnership, derived from the game jar): what the state owns and refills in place is walked by content, field by field under
// the same rules; a borrowed reference (models, registries, caches, other entities) is hashed by identity and never followed, apart
// from reference-free values (all-primitive classes, boxes, strings: content) and live types (never equal). A reference field the
// table doesn't know (mod-added) is borrowed when its declared type is immutable (StateOwnership.mode), else it keys only while
// null: such fields are null-checked before any walk and a walk stops where one is set (unkeyable that frame). So a walk never leaves the
// objects the state owns. Left out: distanceToCameraSq (read by extract code alone, pinned by EntityStateWaveTest), aeterna$ fields
// and X fields (never read for drawing), array elements past a bound field (StateOwnership.BOUNDS). Slot layout: fields, TERMS
// submit terms (SubmitProfile), then the extra bits. Fields are read by a generated class per state class (ReaderGen); a class it
// can't be generated for is never keyed.
public final class StateKey {
   static final byte K_BOOL = 0;
   static final byte K_BYTE = 1;
   static final byte K_CHAR = 2;
   static final byte K_SHORT = 3;
   static final byte K_INT = 4;
   static final byte K_LONG = 5;
   static final byte K_FLOAT = 6;
   static final byte K_DOUBLE = 7;
   // references, by StateOwnership mode
   static final byte K_OWNED = 8;
   static final byte K_OWNED_DEEP = 9;
   static final byte K_BORROWED = 10;
   static final byte K_LIVE = 11;
   static final byte K_UNKNOWN = 12;
   private static final long NULL_HASH = 0x9E3779B97F4A7C15L;
   // bumped every compare: live references hash to it, so they never compare equal
   private static long liveToken;
   // set by a reference the key can't follow (unknown non-null field, unreadable owned class, owned set / map): compare returns -2
   private static boolean unkeyable;
   // nodes hashed (owned objects walked / borrowed references), counted only while LiveStateStats.timed
   private static long walkedNodes;
   private static long borrowedNodes;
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
   // tests only: false = read through the reflective oracle (Field.get per slot) to check the generated readers against it
   static boolean generated = true;
   // live references hashed to the never-equal token
   public static long liveHashes;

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
      // per field: index of the int field bounding this array's live prefix, -1 = none
      final int[] bound;
      final Reflective reflective;
      final Reader generatedReader;
      // walk cost per compare (top-level plans, while LiveStateStats.timed)
      long compares;
      long walked;
      long borrowed;
      long maxNodes;
      long unkeyableCompares;
      // first top-level field found making a compare unkeyable (diagnostic, while LiveStateStats.timed)
      @Nullable String unkeyableBy;
      // gate and submit cost of this class (top-level plans, while LiveStateStats.timed): the compare, then the entity submit by kind
      long gateCount;
      long gateNs;
      final long[] submitCount = new long[3];
      final long[] submitNs = new long[3];
      // top-level plans: whether the gate runs for this class (ReplayRoute)
      @Nullable ReplayRoute route;

      Plan(Class<?> type, Field[] fields, byte[] kinds, String[] names, int[] bound, Reader generatedReader) {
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
         this.bound = bound;
         this.reflective = new Reflective(this);
         this.generatedReader = generatedReader;
      }

      Reader reader() {
         return generated ? this.generatedReader : this.reflective;
      }
   }

   // top-level slots / nested content hash of one class; generated (ReaderGen) or reflective, bit-identical results
   interface Reader {
      void read(Object o, long[] out) throws IllegalAccessException;

      long hash(Object o) throws IllegalAccessException;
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
            out[i] = this.slot(f, i, o);
         }
      }

      @Override
      public long hash(Object o) throws IllegalAccessException {
         long h = mix(31L, System.identityHashCode(o.getClass()));
         Field[] f = this.plan.fields;
         for (int i = 0; i < f.length; i++) {
            h = mix(h, this.slot(f, i, o));
         }
         return h;
      }

      long slot(Field[] f, int i, Object o) throws IllegalAccessException {
         int b = this.plan.bound[i];
         return b >= 0 ? prefix(f[i].get(o), f[b].getInt(o)) : readSlow(f[i], this.plan.kinds[i], o);
      }
   }

   // top-level plans by state class (overlay / prof attribution across classes)
   private static final java.util.Map<Class<?>, Plan> TOP = new java.util.concurrent.ConcurrentHashMap<>();
   private static final ClassValue<Plan> PLANS = new ClassValue<>() {
      @Override
      protected Plan computeValue(Class<?> type) {
         Plan p = plan(type, true);
         if (p != null) {
            p.route = new ReplayRoute(type.getSimpleName().replace("RenderState", ""));
            ReplayRoute.register(p.route);
            TOP.put(type, p);
         }
         return p;
      }
   };
   // classes walked as owned objects (tests: the walk stays inside the owned closure)
   static final java.util.Set<Class<?>> WALKED = java.util.concurrent.ConcurrentHashMap.newKeySet();
   private static final ClassValue<Plan> NESTED = new ClassValue<>() {
      @Override
      protected Plan computeValue(Class<?> type) {
         WALKED.add(type);
         return plan(type, false);
      }
   };
   // reference-free classes (every instance field primitive): hashed by content even when borrowed
   private static final ClassValue<Plan> FLAT = new ClassValue<>() {
      @Override
      protected Plan computeValue(Class<?> type) {
         if (type.isArray() || type.isHidden()) {
            return null;
         }
         for (Class<?> c = type; c != null && c != Object.class; c = c.getSuperclass()) {
            for (Field field : c.getDeclaredFields()) {
               if (!Modifier.isStatic(field.getModifiers()) && !field.getType().isPrimitive()) {
                  return null;
               }
            }
         }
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
         || (top && name.equals("distanceToCameraSq"))
         || (!field.getType().isPrimitive() && StateOwnership.mode(field) == StateOwnership.EXCLUDED);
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
               Aeterna.LOG.warn("[ReplayGate][Plan] {}.{} unreadable ({}): never keyed by content", c.getName(), field.getName(), e.toString());
               return null;
            }
         }
      }
      Field[] f = fields.toArray(new Field[0]);
      byte[] kinds = new byte[f.length];
      String[] names = new String[f.length];
      int[] bound = new int[f.length];
      for (int i = 0; i < f.length; i++) {
         kinds[i] = kindOf(f[i]);
         names[i] = f[i].getName();
         bound[i] = -1;
         String b = StateOwnership.bound(f[i]);
         if (b == null) {
            continue;
         }
         for (int j = 0; j < f.length; j++) {
            if (f[j].getName().equals(b) && f[j].getType() == int.class && f[j].getDeclaringClass() == f[i].getDeclaringClass()) {
               bound[i] = j;
            }
         }
         if (bound[i] < 0 || kinds[i] != K_OWNED_DEEP || !f[i].getType().isArray()) {
            Aeterna.LOG.warn("[ReplayGate][Plan] {}.{}: bound field {} missing: never keyed by content", type.getName(), names[i], b);
            return null;
         }
      }
      Reader reader = ReaderGen.generate(type, f, kinds, bound);
      return reader == null ? null : new Plan(type, f, kinds, names, bound, reader);
   }

   static byte kindOf(Field f) {
      Class<?> t = f.getType();
      if (t == boolean.class) return K_BOOL;
      if (t == byte.class) return K_BYTE;
      if (t == char.class) return K_CHAR;
      if (t == short.class) return K_SHORT;
      if (t == int.class) return K_INT;
      if (t == long.class) return K_LONG;
      if (t == float.class) return K_FLOAT;
      if (t == double.class) return K_DOUBLE;
      return switch (StateOwnership.mode(f)) {
         case StateOwnership.OWNED -> K_OWNED;
         case StateOwnership.OWNED_DEEP -> K_OWNED_DEEP;
         case StateOwnership.BORROWED -> K_BORROWED;
         case StateOwnership.LIVE -> K_LIVE;
         default -> K_UNKNOWN;
      };
   }

   static void markUnkeyable() {
      unkeyable = true;
   }

   static boolean isUnkeyable() {
      return unkeyable;
   }

   // the path to the field that made the key unkeyable ("rightHandItemState.layers[0].mutableMesh:MutableMeshImpl"), read once per
   // class through the reflective oracle
   static String culprit(Plan p, Object state) {
      long w = walkedNodes;
      long b = borrowedNodes;
      try {
         return culpritIn(p, state);
      } catch (IllegalAccessException e) {
         return "?";
      } finally {
         unkeyable = true;
         walkedNodes = w;
         borrowedNodes = b;
      }
   }

   private static String culpritIn(Plan p, Object o) throws IllegalAccessException {
      for (int i = 0; i < p.fields.length; i++) {
         unkeyable = false;
         p.reflective.slot(p.fields, i, o);
         if (unkeyable) {
            return p.names[i] + culpritValue(p.fields[i].get(o), p.kinds[i] == K_OWNED || p.kinds[i] == K_OWNED_DEEP);
         }
      }
      return "?";
   }

   private static String culpritValue(@Nullable Object v, boolean owned) throws IllegalAccessException {
      if (v == null) {
         return "";
      }
      if (!owned || v instanceof java.util.Collection<?> && !(v instanceof List<?>) || v instanceof java.util.Map<?, ?>) {
         return ":" + v.getClass().getSimpleName();
      }
      if (v instanceof Object[] || v instanceof List<?>) {
         List<?> l = v instanceof Object[] a ? java.util.Arrays.asList(a) : (List<?>)v;
         for (int j = 0; j < l.size(); j++) {
            Object e = l.get(j);
            unkeyable = false;
            if (e != null) {
               owned(e, false);
            }
            if (unkeyable) {
               return "[" + j + "]" + culpritValue(e, true);
            }
         }
         return ":" + v.getClass().getSimpleName();
      }
      Plan n = v.getClass().isArray() ? null : NESTED.get(v.getClass());
      return n == null ? ":" + v.getClass().getSimpleName() : "." + culpritIn(n, v);
   }

   /** Slots a state of this class needs (allocate once per entry). -1 = the class can't be keyed (never replayed). */
   public static int slots(Class<?> stateClass) {
      Plan p = PLANS.get(stateClass);
      return p == null ? -1 : p.fields.length + TERMS + 1;
   }

   static @Nullable Plan planOf(Class<?> stateClass) {
      return PLANS.get(stateClass);
   }

   static @Nullable ReplayRoute routeOf(Class<?> stateClass) {
      Plan p = PLANS.get(stateClass);
      return p == null ? null : p.route;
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
            long age = floatBits(((net.minecraft.client.renderer.entity.state.EntityRenderState)state).ageInTicks);
            if (snapshot[p.ageIndex] != age) {
               snapshot[p.ageIndex] = age;
               lastDiffs = -1;
               return AGE_CHANGED;
            }
         }
         liveToken++;
         unkeyable = false;
         boolean counting = LiveStateStats.timed;
         long w0 = walkedNodes;
         long b0 = borrowedNodes;
         p.reader().read(state, v);
         if (counting) {
            long w = walkedNodes - w0;
            long b = borrowedNodes - b0;
            p.compares++;
            p.walked += w;
            p.borrowed += b;
            p.maxNodes = Math.max(p.maxNodes, w + b);
         }
         if (unkeyable) {
            p.unkeyableCompares++;
            if (counting && p.unkeyableBy == null) {
               p.unkeyableBy = culprit(p, state);
            }
            return -2;
         }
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

   static long readSlow(Field field, int kind, Object o) throws IllegalAccessException {
      return switch (kind) {
         case K_BOOL -> field.getBoolean(o) ? 1L : 0L;
         case K_BYTE -> field.getByte(o);
         case K_CHAR -> field.getChar(o);
         case K_SHORT -> field.getShort(o);
         case K_INT -> field.getInt(o);
         case K_LONG -> field.getLong(o);
         case K_FLOAT -> floatBits(field.getFloat(o));
         case K_DOUBLE -> doubleBits(field.getDouble(o));
         default -> ref(field.get(o), kind);
      };
   }

   /** Hash of a reference field's value by its ownership kind (see the class comment). */
   static long ref(@Nullable Object o, int kind) {
      if (o == null) {
         return NULL_HASH;
      }
      return switch (kind) {
         case K_OWNED -> owned(o, false);
         case K_OWNED_DEEP -> owned(o, true);
         case K_BORROWED -> borrowed(o);
         case K_LIVE -> {
            liveHashes++;
            yield liveToken;
         }
         default -> {
            unkeyable = true;
            yield 0L;
         }
      };
   }

   // borrowed fields whose declared type fixes the branch of borrowed() (ReaderGen): same values, no type dispatch
   static long refEnum(@Nullable Object o) {
      if (o == null) {
         return NULL_HASH;
      }
      if (LiveStateStats.timed) {
         borrowedNodes++;
      }
      return System.identityHashCode(o);
   }

   static long refStack(@Nullable Object o) {
      if (o == null) {
         return NULL_HASH;
      }
      if (LiveStateStats.timed) {
         borrowedNodes++;
      }
      return stackKey((ItemStack)o);
   }

   static long refFlat(@Nullable Object o, Reader flat) throws IllegalAccessException {
      if (o == null) {
         return NULL_HASH;
      }
      if (LiveStateStats.timed) {
         borrowedNodes++;
      }
      return flat.hash(o);
   }

   // generated reader of a reference-free final class (every instance is exactly it), null otherwise
   static @Nullable Reader exactFlatReader(Class<?> type) {
      if (!Modifier.isFinal(type.getModifiers()) || type.isArray() || type.isPrimitive() || Number.class.isAssignableFrom(type)
         || type == Boolean.class || type == Character.class || type == String.class || Enum.class.isAssignableFrom(type)
         || ItemStack.class.isAssignableFrom(type)) {
         return null;
      }
      Plan p = FLAT.get(type);
      return p == null ? null : p.generatedReader;
   }

   // the live prefix of a bounded owned array (StateOwnership.BOUNDS)
   static long prefix(@Nullable Object a, int n) {
      if (a == null) {
         return NULL_HASH;
      }
      if (LiveStateStats.timed) {
         walkedNodes++;
      }
      Object[] x = (Object[])a;
      int len = Math.min(Math.max(n, 0), x.length);
      long h = mix(11L, len);
      for (int i = 0; i < len && !unkeyable; i++) {
         h = mix(h, element(x[i], true));
      }
      return h;
   }

   private static long element(@Nullable Object e, boolean deep) {
      return e == null ? NULL_HASH : deep ? owned(e, false) : borrowed(e);
   }

   // an object the state owns: content, its own reference fields by their ownership; deep = container of owned elements
   private static long owned(Object o, boolean deep) {
      if (LiveStateStats.timed) {
         walkedNodes++;
      }
      Class<?> type = o.getClass();
      if (type.isArray()) {
         return hashArray(o, deep);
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
      if (o instanceof List<?> list) {
         long h = mix(17L, list.size());
         if (list instanceof RandomAccess) {
            for (int i = 0, n = list.size(); i < n && !unkeyable; i++) {
               h = mix(h, element(list.get(i), deep));
            }
         } else {
            for (Object e : list) {
               h = mix(h, element(e, deep));
            }
         }
         return h;
      }
      if (o instanceof java.util.Collection<?> || o instanceof java.util.Map<?, ?>) {
         // sets / maps: no allocation-free ordered walk
         unkeyable = true;
         return 0L;
      }
      Plan p = NESTED.get(type);
      if (p == null) {
         unkeyable = true;
         return 0L;
      }
      try {
         return p.reader().hash(o);
      } catch (IllegalAccessException e) {
         unkeyable = true;
         return 0L;
      }
   }

   // a reference handed to the state: identity (its content can't change while the reference stays, StateOwnershipTest reviews
   // every borrowed type), except reference-free values, hashed by content
   private static long borrowed(Object o) {
      if (LiveStateStats.timed) {
         borrowedNodes++;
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
         return stackKey(stack);
      }
      Plan flat = FLAT.get(o.getClass());
      if (flat != null) {
         try {
            return flat.reader().hash(o);
         } catch (IllegalAccessException e) {
            unkeyable = true;
            return 0L;
         }
      }
      return mix(41L, System.identityHashCode(o));
   }

   private static final java.lang.invoke.MethodHandle ITEM = getter(ItemStack.class, "item", Object.class);
   private static final java.lang.invoke.MethodHandle COUNT = getter(ItemStack.class, "count", int.class);
   private static final java.lang.invoke.MethodHandle COMPONENTS = getter(ItemStack.class, "components", Object.class);
   private static final java.lang.invoke.MethodHandle PROTOTYPE = getter(net.minecraft.core.component.PatchedDataComponentMap.class, "prototype", Object.class);
   private static final java.lang.invoke.MethodHandle PATCH = getter(net.minecraft.core.component.PatchedDataComponentMap.class, "patch", Object.class);

   // (Object)type getter of a private field (a static final handle: the JIT folds it into a getfield)
   private static java.lang.invoke.MethodHandle getter(Class<?> owner, String name, Class<?> type) {
      try {
         Field f = owner.getDeclaredField(name);
         f.setAccessible(true);
         return java.lang.invoke.MethodHandles.lookup().unreflectGetter(f).asType(java.lang.invoke.MethodType.methodType(type, Object.class));
      } catch (ReflectiveOperationException e) {
         throw new IllegalStateException(owner.getName() + "." + name, e);
      }
   }

   // States hold copies (vanilla re-copies the held / worn stacks every extract) that are never mutated. A copy shares its source's
   // patch map copy-on-write (PatchedDataComponentMap.copy), and the source clones it before any change: the same item, count,
   // prototype and patch map instance is the same content, whichever copy carries it. Raw fields: no registry lookups.
   static long stackKey(ItemStack stack) {
      try {
         long h = mix(43L, System.identityHashCode((Object)ITEM.invokeExact((Object)stack)));
         h = mix(h, (int)COUNT.invokeExact((Object)stack));
         Object components = (Object)COMPONENTS.invokeExact((Object)stack);
         if (components == null) {
            return mix(h, NULL_HASH);
         }
         h = mix(h, System.identityHashCode((Object)PROTOTYPE.invokeExact(components)));
         return mix(h, System.identityHashCode((Object)PATCH.invokeExact(components)));
      } catch (Throwable t) {
         throw new IllegalStateException(t);
      }
   }

   private static long hashArray(Object a, boolean deep) {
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
         for (int i = 0; i < x.length && !unkeyable; i++) h = mix(h, element(x[i], deep));
      }
      return h;
   }

   // entity submit kinds (noteSubmit): vanilla with nothing recorded, vanilla recorded for a replay, replayed
   public static final int SUB_PLAIN = 0;
   public static final int SUB_RECORD = 1;
   public static final int SUB_REPLAY = 2;

   /** RenderStateCache.replayGate, while LiveStateStats.timed: one compare of this state's class took ns. */
   public static void noteGate(Object state, long ns) {
      Plan p = PLANS.get(state.getClass());
      if (p != null) {
         p.gateCount++;
         p.gateNs += ns;
      }
   }

   /** The entity submit wrap, while LiveStateStats.timed: one submit of this state, by SUB_* kind. */
   public static void noteSubmit(Object state, int kind, long ns) {
      Plan p = PLANS.get(state.getClass());
      if (p != null) {
         p.submitCount[kind]++;
         p.submitNs[kind] += ns;
      }
   }

   private static double avg(long ns, long n) {
      return n == 0L ? 0.0 : (double)ns / n;
   }

   // per compare: what the replays saved against a vanilla submit, minus the compare itself and the recording overhead (negative = the
   // gate costs this class more than vanilla); NaN until both a vanilla and a replayed submit were timed
   static double netNs(Plan p) {
      double plain = avg(p.submitNs[SUB_PLAIN], p.submitCount[SUB_PLAIN]);
      if (p.gateCount == 0L || p.submitCount[SUB_PLAIN] == 0L || p.submitCount[SUB_REPLAY] == 0L) {
         return Double.NaN;
      }
      double saved = p.submitCount[SUB_REPLAY] * (plain - avg(p.submitNs[SUB_REPLAY], p.submitCount[SUB_REPLAY]));
      double record = p.submitCount[SUB_RECORD] * (avg(p.submitNs[SUB_RECORD], p.submitCount[SUB_RECORD]) - plain);
      return (saved - record - p.gateNs) / p.gateCount;
   }

   /** Per keyed class with timed compares, most compares first: compare ns, nodes, submit ns vanilla / replayed, net ns (Entity States HUD). */
   public static String costLine(int n) {
      List<java.util.Map.Entry<Class<?>, Plan>> top = new ArrayList<>();
      for (java.util.Map.Entry<Class<?>, Plan> e : TOP.entrySet()) {
         if (e.getValue().gateCount > 0 || e.getValue().route != null && e.getValue().route.vanillaFrames > 0L) {
            top.add(e);
         }
      }
      top.sort((x, y) -> Long.compare(y.getValue().gateCount + y.getValue().submitCount[SUB_PLAIN], x.getValue().gateCount + x.getValue().submitCount[SUB_PLAIN]));
      StringBuilder sb = new StringBuilder();
      for (int i = 0; i < Math.min(n, top.size()); i++) {
         Plan p = top.get(i).getValue();
         if (sb.length() > 0) {
            sb.append(" | ");
         }
         sb.append(top.get(i).getKey().getSimpleName().replace("RenderState", "")).append(String.format(java.util.Locale.ROOT,
            " cmp %.0fns %.1fn sub %.0f rep %.0f net %+.0fns", avg(p.gateNs, p.gateCount), avg(p.walked + p.borrowed, p.compares),
            avg(p.submitNs[SUB_PLAIN], p.submitCount[SUB_PLAIN]), avg(p.submitNs[SUB_REPLAY], p.submitCount[SUB_REPLAY]), netNs(p)));
         if (p.route != null) {
            sb.append(" route ").append(p.route.hudText());
         }
         if (p.unkeyableCompares > 0) {
            sb.append(" unkeyable ").append(p.unkeyableCompares).append(" by ").append(p.unkeyableBy);
         }
      }
      return sb.length() == 0 ? "-" : sb.toString();
   }

   /** compares, walked, borrowed, max nodes per compare, unkeyable compares of one keyed class (tests). */
   static long[] walkStats(Class<?> stateClass) {
      Plan p = PLANS.get(stateClass);
      return p == null ? new long[5] : new long[]{p.compares, p.walked, p.borrowed, p.maxNodes, p.unkeyableCompares};
   }

   /** Per keyed class: walk (compares, nodes per compare avg / max, walked vs borrowed, unkeyable) and cost (prof JSON). */
   public static String walkJson() {
      StringBuilder sb = new StringBuilder("{");
      for (java.util.Map.Entry<Class<?>, Plan> e : TOP.entrySet()) {
         Plan p = e.getValue();
         if (p.compares == 0 && p.unkeyableCompares == 0 && p.gateCount == 0 && (p.route == null || p.route.vanillaFrames == 0L)) {
            continue;
         }
         if (sb.length() > 1) {
            sb.append(", ");
         }
         long c = Math.max(1L, p.compares);
         double net = netNs(p);
         sb.append(String.format(java.util.Locale.ROOT,
            "\"%s\": {\"compares\": %d, \"nodesAvg\": %.2f, \"nodesMax\": %d, \"walkedAvg\": %.2f, \"borrowedAvg\": %.2f, \"unkeyable\": %d, "
               + "\"unkeyableBy\": \"%s\", \"gateNsAvg\": %.1f, \"submits\": {\"vanilla\": %d, \"recorded\": %d, \"replayed\": %d}, "
               + "\"submitNsAvg\": {\"vanilla\": %.1f, \"recorded\": %.1f, \"replayed\": %.1f}, \"netNsPerCompare\": %s, \"routing\": %s}",
            e.getKey().getSimpleName(), p.compares, (double)(p.walked + p.borrowed) / c, p.maxNodes, (double)p.walked / c, (double)p.borrowed / c,
            p.unkeyableCompares, p.unkeyableBy == null ? "-" : p.unkeyableBy.replace("\"", "'"), avg(p.gateNs, p.gateCount), p.submitCount[SUB_PLAIN], p.submitCount[SUB_RECORD], p.submitCount[SUB_REPLAY],
            avg(p.submitNs[SUB_PLAIN], p.submitCount[SUB_PLAIN]), avg(p.submitNs[SUB_RECORD], p.submitCount[SUB_RECORD]),
            avg(p.submitNs[SUB_REPLAY], p.submitCount[SUB_REPLAY]), Double.isNaN(net) ? "null" : String.format(java.util.Locale.ROOT, "%.1f", net),
            p.route == null ? "null" : p.route.json()));
      }
      return sb.append('}').toString();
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
