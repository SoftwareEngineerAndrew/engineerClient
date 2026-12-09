package io.github.aeterna;

import java.io.File;
import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.FieldVisitor;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.FieldNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;
import org.objectweb.asm.tree.analysis.Analyzer;
import org.objectweb.asm.tree.analysis.AnalyzerException;
import org.objectweb.asm.tree.analysis.Frame;
import org.objectweb.asm.tree.analysis.SourceInterpreter;
import org.objectweb.asm.tree.analysis.SourceValue;

// Derives StateOwnership's table from the game jar. A reference field of an entity render state (or of anything a state owns) is
// owned when some store into it, anywhere in the jar, is a fresh allocation (NEW / array / a method that only returns fresh
// objects / Arrays.copyOf); everything else is borrowed. Container elements likewise, from every AASTORE / add / set / fill into
// the container (through the field or a method returning it). Classes reached by owned fields and elements join the scan.
// Borrowed fields of a StateOwnership.LIVE_TYPES type become L, StateOwnership.UNREAD fields X.
// main(jar) prints the table, the borrowed types and the mixed fields.
public final class StateOwnershipScan {
   static final String ROOT = "net/minecraft/client/renderer/entity/state/EntityRenderState";
   private static final Set<String> ADDS = Set.of("add", "set", "push", "addFirst", "addLast", "addAll");

   private final Map<String, byte[]> bytes = new HashMap<>();
   private final Map<String, String> sup = new HashMap<>();
   private final Map<String, Integer> access = new HashMap<>();
   private final Map<String, List<FieldNode>> fields = new HashMap<>();
   private final Map<String, Set<String>> puts = new HashMap<>();
   private final Map<String, Set<String>> gets = new HashMap<>();
   private final Map<String, Set<String>> calls = new HashMap<>();
   private final Map<String, ClassNode> nodes = new HashMap<>();
   private final Map<String, Frame<SourceValue>[]> frames = new HashMap<>();
   private final Map<String, Set<String>> freshMemo = new HashMap<>();

   /** "owner.field" -> mode: O owned / B borrowed / N never stored, then the element mode (O / B) for owned object containers. */
   public final TreeMap<String, String> table = new TreeMap<>();
   /** declared type (internal name) of every borrowed field / element -> "owner.field" that hold it. */
   public final TreeMap<String, TreeSet<String>> borrowedTypes = new TreeMap<>();
   /** fields and elements with both fresh and borrowed stores (walked; listed for review). */
   public final TreeSet<String> mixed = new TreeSet<>();
   /** owner -> owned classes its owned fields / elements allocate (for the acyclicity check). */
   public final TreeMap<String, TreeSet<String>> ownedEdges = new TreeMap<>();
   public final TreeSet<String> closure = new TreeSet<>();

   public static StateOwnershipScan of(File jar) throws IOException {
      StateOwnershipScan s = new StateOwnershipScan();
      s.index(jar);
      s.run();
      return s;
   }

   public static void main(String[] args) throws IOException {
      StateOwnershipScan s = of(new File(args[0]));
      System.out.print(s.text());
      System.out.println("# borrowed types");
      s.borrowedTypes.forEach((k, v) -> System.out.println("# " + k + " " + v));
      System.out.println("# mixed " + s.mixed);
   }

   public String text() {
      StringBuilder sb = new StringBuilder();
      this.table.forEach((k, v) -> sb.append(k).append(' ').append(v).append('\n'));
      return sb.toString();
   }

   private void index(File file) throws IOException {
      try (JarFile jar = new JarFile(file)) {
         for (Enumeration<JarEntry> e = jar.entries(); e.hasMoreElements(); ) {
            JarEntry je = e.nextElement();
            if (!je.getName().endsWith(".class")) {
               continue;
            }
            byte[] b = jar.getInputStream(je).readAllBytes();
            ClassReader cr = new ClassReader(b);
            String name = cr.getClassName();
            this.bytes.put(name, b);
            this.sup.put(name, cr.getSuperName());
            this.access.put(name, cr.getAccess());
            List<FieldNode> fl = new ArrayList<>();
            this.fields.put(name, fl);
            cr.accept(new ClassVisitor(Opcodes.ASM9) {
               @Override
               public FieldVisitor visitField(int acc, String n, String d, String sig, Object v) {
                  if ((acc & Opcodes.ACC_STATIC) == 0) {
                     fl.add(new FieldNode(acc, n, d, sig, v));
                  }
                  return null;
               }

               @Override
               public MethodVisitor visitMethod(int acc, String mn, String md, String sig, String[] ex) {
                  String self = name + "#" + mn + "#" + md;
                  return new MethodVisitor(Opcodes.ASM9) {
                     @Override
                     public void visitFieldInsn(int op, String o, String n, String d) {
                        if (op == Opcodes.PUTFIELD) {
                           StateOwnershipScan.this.puts.computeIfAbsent(o + "." + n, k -> new LinkedHashSet<>()).add(self);
                        } else if (op == Opcodes.GETFIELD) {
                           StateOwnershipScan.this.gets.computeIfAbsent(o + "." + n, k -> new LinkedHashSet<>()).add(self);
                        }
                     }

                     @Override
                     public void visitMethodInsn(int op, String o, String n, String d, boolean itf) {
                        StateOwnershipScan.this.calls.computeIfAbsent(o + "." + n + d, k -> new LinkedHashSet<>()).add(self);
                     }
                  };
               }
            }, ClassReader.SKIP_FRAMES);
         }
      }
   }

   private void run() {
      Deque<String> work = new ArrayDeque<>();
      for (String c : this.sup.keySet()) {
         if (sub(c, ROOT)) {
            this.closure.add(c);
            work.add(c);
         }
      }
      while (!work.isEmpty()) {
         String c = work.poll();
         for (FieldNode f : this.fields.getOrDefault(c, List.of())) {
            if (f.desc.length() == 1 || (f.access & Opcodes.ACC_SYNTHETIC) != 0) {
               continue;
            }
            String key = c + "." + f.name;
            if (StateOwnership.UNREAD.contains(key)) {
               this.table.put(key, "X");
               continue;
            }
            Set<String> fresh = new TreeSet<>();
            boolean[] other = new boolean[1];
            boolean[] copiedForeign = new boolean[1];
            boolean stored = this.stores(c, f.name, fresh, other, copiedForeign);
            String mode = !stored ? "N" : fresh.isEmpty() ? "B" : "O";
            if (!fresh.isEmpty() && other[0]) {
               this.mixed.add(key);
            }
            if (mode.equals("B")) {
               Type t = Type.getType(f.desc);
               String declared = t.getSort() == Type.ARRAY ? t.getElementType().getInternalName() : t.getInternalName();
               this.borrowedTypes.computeIfAbsent(declared, k -> new TreeSet<>()).add(key);
               if (StateOwnership.LIVE_TYPES.contains(declared)) {
                  mode = "L";
               }
            }
            if (mode.equals("O") && container(f.desc)) {
               Set<String> elFresh = new TreeSet<>();
               boolean[] elOther = new boolean[]{copiedForeign[0]};
               this.elements(c, f.name, elFresh, elOther);
               mode += elFresh.isEmpty() ? "B" : "O";
               if (!elFresh.isEmpty() && elOther[0]) {
                  this.mixed.add(key + "[]");
               }
               if (elFresh.isEmpty()) {
                  this.borrowedTypes.computeIfAbsent(elementType(f), k -> new TreeSet<>()).add(key + "[]");
               }
               fresh.addAll(elFresh);
            }
            this.table.put(key, mode);
            for (String t : fresh) {
               if (t.startsWith("[")) {
                  continue;
               }
               for (String k = t; k != null && this.sup.containsKey(k); k = this.sup.get(k)) {
                  this.ownedEdges.computeIfAbsent(c, x -> new TreeSet<>()).add(k);
                  if (this.closure.add(k)) {
                     work.add(k);
                  }
               }
            }
         }
      }
   }

   static boolean container(String desc) {
      return desc.startsWith("[L") || desc.startsWith("[[") || desc.equals("Ljava/util/List;") || desc.equals("Ljava/util/Collection;")
         || desc.startsWith("Ljava/util/ArrayList") || desc.startsWith("Lit/unimi/dsi/fastutil/objects/");
   }

   private static String elementType(FieldNode f) {
      if (f.desc.startsWith("[")) {
         return Type.getType(f.desc).getElementType().getInternalName();
      }
      if (f.signature != null) {
         int lt = f.signature.indexOf('<');
         if (lt >= 0 && f.signature.charAt(lt + 1) == 'L') {
            String arg = f.signature.substring(lt + 2);
            int end = arg.indexOf(';');
            int gen = arg.indexOf('<');
            return arg.substring(0, gen >= 0 && gen < end ? gen : end);
         }
      }
      return "java/lang/Object";
   }

   private boolean sub(String c, String s) {
      for (String k = c; k != null; k = this.sup.get(k)) {
         if (k.equals(s)) {
            return true;
         }
      }
      return false;
   }

   private String declaring(String owner, String name) {
      for (String k = owner; k != null; k = this.sup.get(k)) {
         for (FieldNode f : this.fields.getOrDefault(k, List.of())) {
            if (f.name.equals(name)) {
               return k;
            }
         }
      }
      return null;
   }

   private ClassNode node(String c) {
      return this.nodes.computeIfAbsent(c, k -> {
         ClassNode n = new ClassNode();
         new ClassReader(this.bytes.get(k)).accept(n, ClassReader.SKIP_FRAMES);
         return n;
      });
   }

   private MethodNode method(String ref) {
      String[] p = ref.split("#");
      for (MethodNode m : this.node(p[0]).methods) {
         if (m.name.equals(p[1]) && m.desc.equals(p[2])) {
            return m;
         }
      }
      throw new IllegalStateException(ref);
   }

   private Frame<SourceValue>[] frames(String ref) {
      return this.frames.computeIfAbsent(ref, r -> {
         try {
            return new Analyzer<>(new SourceInterpreter()).analyze(r.substring(0, r.indexOf('#')), this.method(r));
         } catch (AnalyzerException e) {
            throw new IllegalStateException(r, e);
         }
      });
   }

   private boolean refersTo(String ref, String decl, String name) {
      int dot = ref.lastIndexOf('.');
      return ref.substring(dot + 1).equals(name) && decl.equals(this.declaring(ref.substring(0, dot), name));
   }

   // every PUTFIELD of the field: fresh types into fresh, other[0] when some store is not fresh
   private boolean stores(String decl, String name, Set<String> fresh, boolean[] other, boolean[] copiedForeign) {
      boolean any = false;
      for (Map.Entry<String, Set<String>> e : this.puts.entrySet()) {
         if (!this.refersTo(e.getKey(), decl, name)) {
            continue;
         }
         for (String m : e.getValue()) {
            MethodNode mn = this.method(m);
            Frame<SourceValue>[] fr = this.frames(m);
            for (int i = 0; i < mn.instructions.size(); i++) {
               if (mn.instructions.get(i) instanceof FieldInsnNode fi && fi.getOpcode() == Opcodes.PUTFIELD && (fi.owner + "." + fi.name).equals(e.getKey()) && fr[i] != null) {
                  any = true;
                  for (AbstractInsnNode src : this.roots(mn, fr, fr[i].getStack(fr[i].getStackSize() - 1))) {
                     if (src instanceof MethodInsnNode mi && copyOf(mi)) {
                        Frame<SourceValue> f = fr[mn.instructions.indexOf(mi)];
                        if (!this.isField(mn, fr, f.getStack(f.getStackSize() - 2), decl, name, Set.of())) {
                           copiedForeign[0] = true;
                        }
                     }
                     this.classify(src, fresh, other);
                  }
               }
            }
         }
      }
      return any;
   }

   // element stores into the container field (directly or through a method returning it)
   private void elements(String decl, String name, Set<String> fresh, boolean[] other) {
      Set<String> accessors = new TreeSet<>();
      Set<String> methods = new LinkedHashSet<>();
      for (Map.Entry<String, Set<String>> e : this.gets.entrySet()) {
         if (this.refersTo(e.getKey(), decl, name)) {
            methods.addAll(e.getValue());
         }
      }
      for (String m : List.copyOf(methods)) {
         MethodNode mn = this.method(m);
         Frame<SourceValue>[] fr = this.frames(m);
         for (int i = 0; i < mn.instructions.size(); i++) {
            if (mn.instructions.get(i).getOpcode() == Opcodes.ARETURN && fr[i] != null && this.isField(mn, fr, fr[i].getStack(fr[i].getStackSize() - 1), decl, name, Set.of())) {
               String[] p = m.split("#");
               accessors.add(p[1] + p[2]);
               for (Map.Entry<String, Set<String>> c : this.calls.entrySet()) {
                  String k = c.getKey();
                  int dot = k.indexOf('(');
                  String owner = k.substring(0, k.lastIndexOf('.', dot));
                  if (k.substring(owner.length() + 1).equals(p[1] + p[2]) && this.sub(owner, p[0])) {
                     methods.addAll(c.getValue());
                  }
               }
            }
         }
      }
      for (String m : methods) {
         MethodNode mn = this.method(m);
         Frame<SourceValue>[] fr = this.frames(m);
         for (int i = 0; i < mn.instructions.size(); i++) {
            AbstractInsnNode in = mn.instructions.get(i);
            Frame<SourceValue> f = fr[i];
            if (f == null) {
               continue;
            }
            int sz = f.getStackSize();
            SourceValue value = null;
            if (in.getOpcode() == Opcodes.AASTORE && this.isField(mn, fr, f.getStack(sz - 3), decl, name, accessors)) {
               value = f.getStack(sz - 1);
            } else if (in instanceof MethodInsnNode mi) {
               int n = Type.getArgumentTypes(mi.desc).length;
               if (mi.owner.equals("java/util/Arrays") && mi.name.equals("fill") && mi.desc.endsWith("Ljava/lang/Object;)V")
                  && this.isField(mn, fr, f.getStack(sz - n), decl, name, accessors)) {
                  value = f.getStack(sz - 1);
               } else if (mi.owner.equals("java/lang/System") && mi.name.equals("arraycopy") && this.isField(mn, fr, f.getStack(sz - 3), decl, name, accessors)
                  && !this.isField(mn, fr, f.getStack(sz - 5), decl, name, accessors)) {
                  other[0] = true;
               } else if (mi.getOpcode() != Opcodes.INVOKESTATIC && n > 0 && ADDS.contains(mi.name)
                  && this.isField(mn, fr, f.getStack(sz - n - 1), decl, name, accessors)) {
                  value = f.getStack(sz - 1);
               }
            }
            if (value != null) {
               for (AbstractInsnNode src : this.roots(mn, fr, value)) {
                  this.classify(src, fresh, other);
               }
            }
         }
      }
   }

   private void classify(AbstractInsnNode src, Set<String> fresh, boolean[] other) {
      if (src == null) {
         other[0] = true;
         return;
      }
      switch (src.getOpcode()) {
         case Opcodes.ACONST_NULL -> {
         }
         case Opcodes.NEW -> fresh.add(((TypeInsnNode)src).desc);
         case Opcodes.ANEWARRAY, Opcodes.NEWARRAY, Opcodes.MULTIANEWARRAY -> fresh.add("[");
         case Opcodes.INVOKEVIRTUAL, Opcodes.INVOKESTATIC, Opcodes.INVOKEINTERFACE, Opcodes.INVOKESPECIAL -> {
            MethodInsnNode mi = (MethodInsnNode)src;
            Set<String> types = new TreeSet<>();
            if (copyOf(mi)) {
               fresh.add("[");
            } else if (this.freshCall(mi, types)) {
               fresh.addAll(types);
            } else {
               other[0] = true;
            }
         }
         default -> other[0] = true;
      }
   }

   private static boolean copyOf(MethodInsnNode mi) {
      return mi.owner.equals("java/util/Arrays") && mi.name.equals("copyOf") && mi.desc.startsWith("([Ljava/lang/Object;");
   }

   // a method of the jar that can't be overridden and returns only fresh objects (or null)
   private boolean freshCall(MethodInsnNode mi, Set<String> types) {
      String key = mi.owner + "." + mi.name + mi.desc;
      Set<String> memo = this.freshMemo.get(key);
      if (memo != null) {
         types.addAll(memo);
         return !memo.isEmpty();
      }
      this.freshMemo.put(key, Set.of());
      String owner = mi.owner;
      MethodNode target = null;
      for (String k = owner; k != null && this.bytes.containsKey(k) && target == null; k = this.sup.get(k)) {
         for (MethodNode m : this.node(k).methods) {
            if (m.name.equals(mi.name) && m.desc.equals(mi.desc)) {
               target = m;
               owner = k;
               break;
            }
         }
      }
      if (target == null || (target.access & Opcodes.ACC_ABSTRACT) != 0) {
         return false;
      }
      boolean exact = mi.getOpcode() == Opcodes.INVOKESTATIC || mi.getOpcode() == Opcodes.INVOKESPECIAL
         || (target.access & (Opcodes.ACC_PRIVATE | Opcodes.ACC_FINAL)) != 0 || (this.access.get(owner) & Opcodes.ACC_FINAL) != 0;
      if (!exact) {
         return false;
      }
      String ref = owner + "#" + target.name + "#" + target.desc;
      Frame<SourceValue>[] fr = this.frames(ref);
      Set<String> out = new TreeSet<>();
      boolean[] other = new boolean[1];
      boolean returns = false;
      for (int i = 0; i < target.instructions.size(); i++) {
         if (target.instructions.get(i).getOpcode() == Opcodes.ARETURN && fr[i] != null) {
            returns = true;
            for (AbstractInsnNode src : this.roots(target, fr, fr[i].getStack(fr[i].getStackSize() - 1))) {
               this.classify(src, out, other);
            }
         }
      }
      boolean fresh = returns && !other[0] && !out.isEmpty();
      this.freshMemo.put(key, fresh ? out : Set.of());
      types.addAll(fresh ? out : Set.of());
      return fresh;
   }

   private boolean isField(MethodNode mn, Frame<SourceValue>[] fr, SourceValue v, String decl, String name, Set<String> accessors) {
      for (AbstractInsnNode src : this.roots(mn, fr, v)) {
         if (src instanceof FieldInsnNode fi && fi.getOpcode() == Opcodes.GETFIELD && this.refersTo(fi.owner + "." + fi.name, decl, name)) {
            return true;
         }
         if (src instanceof MethodInsnNode mi && accessors.contains(mi.name + mi.desc) && this.sub(mi.owner, decl)) {
            return true;
         }
      }
      return false;
   }

   // the instructions that produced a value: through locals, casts and dups; null = a parameter
   private Set<AbstractInsnNode> roots(MethodNode mn, Frame<SourceValue>[] fr, SourceValue v) {
      Set<AbstractInsnNode> out = new LinkedHashSet<>();
      this.roots(mn, fr, v, out, new HashSet<>());
      return out;
   }

   private void roots(MethodNode mn, Frame<SourceValue>[] fr, SourceValue v, Set<AbstractInsnNode> out, Set<AbstractInsnNode> seen) {
      if (v.insns.isEmpty()) {
         out.add(null);
         return;
      }
      for (AbstractInsnNode in : v.insns) {
         if (!seen.add(in)) {
            continue;
         }
         Frame<SourceValue> f = fr[mn.instructions.indexOf(in)];
         switch (in.getOpcode()) {
            case Opcodes.CHECKCAST, Opcodes.DUP, Opcodes.DUP_X1, Opcodes.DUP_X2, Opcodes.ASTORE -> this.roots(mn, fr, f.getStack(f.getStackSize() - 1), out, seen);
            case Opcodes.ALOAD -> this.roots(mn, fr, f.getLocal(((VarInsnNode)in).var), out, seen);
            default -> out.add(in);
         }
      }
   }
}
