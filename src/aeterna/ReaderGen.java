package io.github.aeterna;

import java.lang.invoke.MethodHandles;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;

// StateKey.Reader as straight-line getfields in a hidden class (one per keyed class): the same values StateKey.readSlow returns,
// without a reflective call per field. Fields the hidden class can't link to (non-public) go through readSlow.
final class ReaderGen {
   private static final String KEY = "io/github/aeterna/StateKey";
   private static int serial;

   private ReaderGen() {
   }

   static StateKey.@Nullable Reader generate(Class<?> type, Field[] fields, byte[] kinds) {
      try {
         byte[] bytes = bytes(type, fields, kinds);
         Class<?> c = MethodHandles.lookup().defineHiddenClass(bytes, true).lookupClass();
         return (StateKey.Reader)c.getDeclaredConstructor(Field[].class).newInstance((Object)fields.clone());
      } catch (Throwable e) {
         Aeterna.LOG.warn("[ReplayGate][Reader] {}: generated reader unavailable ({}), reading by reflection", type.getName(), e.toString());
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

   static byte[] bytes(Class<?> type, Field[] fields, byte[] kinds) {
      String name = "io/github/aeterna/StateKeyReader" + serial++;
      ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_MAXS);
      cw.visit(Opcodes.V17, Opcodes.ACC_FINAL | Opcodes.ACC_SUPER, name, null, "java/lang/Object", new String[]{KEY + "$Reader"});
      cw.visitField(Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL, "f", "[Ljava/lang/reflect/Field;", null, null).visitEnd();

      MethodVisitor init = cw.visitMethod(0, "<init>", "([Ljava/lang/reflect/Field;)V", null, null);
      init.visitCode();
      init.visitVarInsn(Opcodes.ALOAD, 0);
      init.visitMethodInsn(Opcodes.INVOKESPECIAL, "java/lang/Object", "<init>", "()V", false);
      init.visitVarInsn(Opcodes.ALOAD, 0);
      init.visitVarInsn(Opcodes.ALOAD, 1);
      init.visitFieldInsn(Opcodes.PUTFIELD, name, "f", "[Ljava/lang/reflect/Field;");
      init.visitInsn(Opcodes.RETURN);
      init.visitMaxs(0, 0);
      init.visitEnd();

      boolean castable = linkable(type);
      String owner = Type.getInternalName(type);

      MethodVisitor read = cw.visitMethod(Opcodes.ACC_PUBLIC, "read", "(Ljava/lang/Object;[J)V", null, null);
      read.visitCode();
      cast(read, castable, owner);
      for (int i = 0; i < fields.length; i++) {
         read.visitVarInsn(Opcodes.ALOAD, 2);
         push(read, i);
         value(read, name, castable, fields[i], kinds[i], i, false);
         read.visitInsn(Opcodes.LASTORE);
      }
      read.visitInsn(Opcodes.RETURN);
      read.visitMaxs(0, 0);
      read.visitEnd();

      MethodVisitor hash = cw.visitMethod(Opcodes.ACC_PUBLIC, "hash", "(Ljava/lang/Object;I)J", null, null);
      hash.visitCode();
      cast(hash, castable, owner);
      hash.visitLdcInsn(31L);
      hash.visitVarInsn(Opcodes.ALOAD, 1);
      hash.visitMethodInsn(Opcodes.INVOKEVIRTUAL, "java/lang/Object", "getClass", "()Ljava/lang/Class;", false);
      hash.visitMethodInsn(Opcodes.INVOKESTATIC, "java/lang/System", "identityHashCode", "(Ljava/lang/Object;)I", false);
      hash.visitInsn(Opcodes.I2L);
      hash.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "mix", "(JJ)J", false);
      for (int i = 0; i < fields.length; i++) {
         value(hash, name, castable, fields[i], kinds[i], i, true);
         hash.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "mix", "(JJ)J", false);
      }
      hash.visitInsn(Opcodes.LRETURN);
      hash.visitMaxs(0, 0);
      hash.visitEnd();

      cw.visitEnd();
      return cw.toByteArray();
   }

   // local 3 = the object, cast to its class when linkable
   private static void cast(MethodVisitor mv, boolean castable, String owner) {
      mv.visitVarInsn(Opcodes.ALOAD, 1);
      if (castable) {
         mv.visitTypeInsn(Opcodes.CHECKCAST, owner);
      }
      mv.visitVarInsn(Opcodes.ASTORE, 3);
   }

   // pushes the slot value (long) of field i; references hash at depth 0 (read) or depth + 1 (hash)
   private static void value(MethodVisitor mv, String self, boolean castable, Field field, byte kind, int i, boolean nested) {
      if (castable && Modifier.isPublic(field.getModifiers()) && linkable(field.getDeclaringClass())) {
         mv.visitVarInsn(Opcodes.ALOAD, 3);
         mv.visitFieldInsn(Opcodes.GETFIELD, Type.getInternalName(field.getDeclaringClass()), field.getName(), Type.getDescriptor(field.getType()));
         switch (kind) {
            case StateKey.K_LONG -> {
            }
            case StateKey.K_FLOAT -> mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "floatBits", "(F)J", false);
            case StateKey.K_DOUBLE -> mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "doubleBits", "(D)J", false);
            case StateKey.K_REF -> {
               depth(mv, nested);
               mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "hash", "(Ljava/lang/Object;I)J", false);
            }
            default -> mv.visitInsn(Opcodes.I2L);
         }
         return;
      }
      mv.visitVarInsn(Opcodes.ALOAD, 0);
      mv.visitFieldInsn(Opcodes.GETFIELD, self, "f", "[Ljava/lang/reflect/Field;");
      push(mv, i);
      mv.visitInsn(Opcodes.AALOAD);
      push(mv, kind);
      mv.visitVarInsn(Opcodes.ALOAD, 1);
      depth(mv, nested);
      mv.visitMethodInsn(Opcodes.INVOKESTATIC, KEY, "readSlow", "(Ljava/lang/reflect/Field;ILjava/lang/Object;I)J", false);
   }

   private static void depth(MethodVisitor mv, boolean nested) {
      if (nested) {
         mv.visitVarInsn(Opcodes.ILOAD, 2);
         mv.visitInsn(Opcodes.ICONST_1);
         mv.visitInsn(Opcodes.IADD);
      } else {
         mv.visitInsn(Opcodes.ICONST_0);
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
