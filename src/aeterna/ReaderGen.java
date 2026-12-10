package io.github.aeterna;

import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.ConstantDynamic;
import org.objectweb.asm.Handle;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

// StateKey.Reader as straight-line field reads in a hidden class (one per keyed class): the same values StateKey.readSlow returns.
// Public fields are plain getfields; any other field is a getter handle in the class data, loaded as a constant (condy), so the JIT
// folds it into a getfield. No reflection per read.
final class ReaderGen {
   private static final String KEY = "io/github/aeterna/StateKey";
   private static final Handle CLASS_DATA_AT = new Handle(Opcodes.H_INVOKESTATIC, "java/lang/invoke/MethodHandles", "classDataAt",
      "(Ljava/lang/invoke/MethodHandles$Lookup;Ljava/lang/String;Ljava/lang/Class;I)Ljava/lang/Object;", false);
   private static int serial;

   private ReaderGen() {
   }

   static StateKey.@Nullable Reader generate(Class<?> type, Field[] fields, byte[] kinds, int[] bound) {
      try {
         List<Object> data = new ArrayList<>();
         byte[] bytes = bytes(type, fields, kinds, bound, data);
         Class<?> c = MethodHandles.lookup().defineHiddenClassWithClassData(bytes, List.copyOf(data), true).lookupClass();
         return (StateKey.Reader)c.getDeclaredConstructor().newInstance();
      } catch (Throwable e) {
         Aeterna.LOG.warn("[ReplayGate][Reader] {}: no generated reader ({}): never keyed", type.getName(), e.toString());
         return null;
      }
   }

   static boolean linkable(Class<?> c) {
      for (Class<?> k = c; k != null; k = k.getEnclosingClass()) {
         if (!Modifier.isPublic(k.getModifiers())) {
            return false;
         }
      }
      return true;
   }

   static boolean direct(Class<?> type, Field field) {
      return linkable(type) && Modifier.isPublic(field.getModifiers()) && linkable(field.getDeclaringClass());
   }

   // data receives the class data: an (Object)T getter handle per field that is not a direct getfield, the reader of each borrowed
   // field's exact flat type
   static byte[] bytes(Class<?> type, Field[] fields, byte[] kinds, int[] bound, List<Object> data) throws IllegalAccessException {
      String name = "io/github/aeterna/StateKeyReader" + serial++;
      ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
      cw.visit(Opcodes.V17, Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, name, null, "java/lang/Object", new String[]{KEY + "$Reader"});

      MethodVisitor init = cw.visitMethod(0, "<init>", "()V", null, null);
      init.visitCode();
      init.visitVarInsn(Opcodes.ALOAD, 0);
      init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
      init.visitInsn(Opcodes.RETURN);
      init.visitMaxs(0, 0);
      init.visitEnd();

      String owner = Type.getInternalName(type);
      MethodHandles.Lookup lookup = MethodHandles.lookup();
      int[] slot = new int[fields.length];
      int[] flat = new int[fields.length];
      for (int i = 0; i < fields.length; i++) {
         Class<?> t = fields[i].getType();
         if (direct(type, fields[i])) {
            slot[i] = -1;
         } else {
            slot[i] = data.size();
            data.add(lookup.unreflectGetter(fields[i]).asType(MethodType.methodType(t.isPrimitive() ? t : Object.class, Object.class)));
         }
         StateKey.Reader r = kinds[i] == StateKey.K_BORROWED ? StateKey.exactFlatReader(t) : null;
         flat[i] = r == null ? -1 : data.size();
         if (r != null) {
            data.add(r);
         }
      }

      MethodVisitor read = cw.visitMethod(Opcodes.ACC_PUBLIC, "read", "(Ljava/lang/Object;[J)V", null, null);
      read.visitCode();
      cast(read, type, owner);
      for (int i = 0; i < fields.length; i++) {
         read.visitVarInsn(Opcodes.ALOAD, 2);
         push(read, i);
         value(read, fields, kinds, slot, bound, flat, i);
         read.visitInsn(Opcodes.LASTORE);
      }
      read.visitInsn(Opcodes.RETURN);
      read.visitMaxs(0, 0);
      read.visitEnd();

      MethodVisitor hash = cw.visitMethod(Opcodes.ACC_PUBLIC, "hash", "(Ljava/lang/Object;)J", null, null);
      hash.visitCode();
      cast(hash, type, owner);
      hash.visitLdcInsn(31L);
      hash.visitVarInsn(Opcodes.ALOAD, 1);
      hash.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
      hash.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "identityHashCode", "(Ljava/lang/Object;)I", false);
      hash.visitInsn(Opcodes.I2L);
      hash.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "mix", "(JJ)J", false);
      for (int i = 0; i < fields.length; i++) {
         value(hash, fields, kinds, slot, bound, flat, i);
         hash.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "mix", "(JJ)J", false);
      }
      hash.visitInsn(Opcodes.LRETURN);
      hash.visitMaxs(0, 0);
      hash.visitEnd();

      cw.visitEnd();
      return cw.toByteArray();
   }

   // local 3 = the object, cast to its class when linkable
   private static void cast(MethodVisitor mv, Class<?> type, String owner) {
      mv.visitVarInsn(Opcodes.ALOAD, 1);
      if (linkable(type)) {
         mv.visitTypeInsn(Opcodes.CHECKCAST, owner);
      }
      mv.visitVarInsn(Opcodes.ASTORE, 3);
   }

   // pushes field i as declared (references erased to Object)
   private static void raw(MethodVisitor mv, Field field, int getter) {
      mv.visitVarInsn(Opcodes.ALOAD, 3);
      if (getter < 0) {
         mv.visitFieldInsn(Opcodes.GETFIELD, Type.getInternalName(field.getDeclaringClass()), field.getName(), Type.getDescriptor(field.getType()));
         return;
      }
      mv.visitLdcInsn(new ConstantDynamic("_", "Ljava/lang/invoke/MethodHandle;", CLASS_DATA_AT, getter));
      mv.visitInsn(Opcodes.SWAP);
      String ret = field.getType().isPrimitive() ? Type.getDescriptor(field.getType()) : "Ljava/lang/Object;";
      mv.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/invoke/MethodHandle", "invokeExact", "(Ljava/lang/Object;)" + ret, false);
   }

   // pushes the slot value (long) of field i; references through StateKey.ref with their ownership kind (borrowed enums, stacks and
   // exact flat types straight to their hash), a bounded array through StateKey.prefix with its live length
   private static void value(MethodVisitor mv, Field[] fields, byte[] kinds, int[] getter, int[] bound, int[] flat, int i) {
      raw(mv, fields[i], getter[i]);
      if (bound[i] >= 0) {
         raw(mv, fields[bound[i]], getter[bound[i]]);
         mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "prefix", "(Ljava/lang/Object;I)J", false);
         return;
      }
      switch (kinds[i]) {
         case StateKey.K_LONG -> {
         }
         case StateKey.K_FLOAT -> mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "floatBits", "(F)J", false);
         case StateKey.K_DOUBLE -> mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "doubleBits", "(D)J", false);
         case StateKey.K_BOOL, StateKey.K_BYTE, StateKey.K_CHAR, StateKey.K_SHORT, StateKey.K_INT -> mv.visitInsn(Opcodes.I2L);
         default -> {
            Class<?> t = fields[i].getType();
            if (flat[i] >= 0) {
               mv.visitLdcInsn(new ConstantDynamic("_", "L" + KEY + "$Reader;", CLASS_DATA_AT, flat[i]));
               mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "refFlat", "(Ljava/lang/Object;L" + KEY + "$Reader;)J", false);
            } else if (kinds[i] == StateKey.K_BORROWED && Enum.class.isAssignableFrom(t)) {
               mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "refEnum", "(Ljava/lang/Object;)J", false);
            } else if (kinds[i] == StateKey.K_BORROWED && net.minecraft.world.item.ItemStack.class.isAssignableFrom(t)) {
               mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "refStack", "(Ljava/lang/Object;)J", false);
            } else {
               push(mv, kinds[i]);
               mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "ref", "(Ljava/lang/Object;I)J", false);
            }
         }
      }
   }

   private static void push(MethodVisitor mv, int v) {
      if (v <= 5) {
         mv.visitInsn(Opcodes.ICONST_0 + v);
      } else if (v <= Byte.MAX_VALUE) {
         mv.visitIntInsn(Opcodes.BIPUSH, v);
      } else {
         mv.visitIntInsn(Opcodes.SIPUSH, v);
      }
   }
}
