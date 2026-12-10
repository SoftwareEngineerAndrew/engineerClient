package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.IOException;
import java.io.InputStream;
import java.net.JarURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.FieldInsnNode;
import org.objectweb.asm.tree.IntInsnNode;
import org.objectweb.asm.tree.LdcInsnNode;
import org.objectweb.asm.tree.LocalVariableNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.objectweb.asm.tree.TypeInsnNode;
import org.objectweb.asm.tree.VarInsnNode;

// Every injector handler of every mixin config, against the classes on the test classpath (Minecraft, its libraries, Sodium 0.9.4,
// our own code), selected the way Mixin 0.8.7 selects them: a selector without a quantifier takes the FIRST matching method
// (MemberInfo.configure(SELECT_MEMBER) -> Quantifier.SINGLE), a /regex/ selector takes every match (MemberMatcher max = MAX_VALUE,
// static targets skipped for an instance handler), injection points per @At (ordinal, opcode, slice), ModifyVariable discriminators
// per LocalVariableDiscriminator (implicit = exactly one local of the type, ordinal counts same-type locals in slot order, STORE read
// at the instruction after the store). Each selector must match a method and each handler must reach max(1, MixinGate.need) points.
// The runtime audit (MixinGate) checks the same handlers on the final classes in game; this catches a drifted descriptor before a build.
// delta-audit port of away-1210 e8bd1250: MixinGate.value/injector/need and MixinAuditPlugin do not exist on main; the helpers are
// local copies and the plugin check asks whether a config reaches main's MixinGate.report. Selection rules are unchanged.
class MixinInjectionPointsTest {
   private static final String MIXIN = "Lorg/spongepowered/asm/mixin/Mixin;";
   private static final String PSEUDO = "Lorg/spongepowered/asm/mixin/Pseudo;";
   private static final String ANNOTATION_TYPE = "Lorg/spongepowered/asm/mixin/injection/struct/InjectionInfo$AnnotationType;";
   private static final List<String> OURS = List.of("com/adm/", "com/engineerclient/", "com/devgineerclient/", "io/github/aeterna/");
   private static final List<String> MUST_RESOLVE = List.of("net/minecraft/", "com/mojang/");

   record Config(String file, String pkg, String plugin, int defaultRequire, List<String> mixins) {
   }

   static List<Config> configs() throws IOException {
      List<Config> out = new ArrayList<>();
      try (Stream<Path> files = Files.list(Path.of("src/resources"))) {
         for (Path p : files.filter(f -> f.getFileName().toString().endsWith(".mixins.json")).sorted().toList()) {
            JsonObject o = JsonParser.parseString(Files.readString(p, StandardCharsets.UTF_8)).getAsJsonObject();
            List<String> mixins = new ArrayList<>();
            for (String key : new String[]{"mixins", "client", "server"}) {
               if (o.has(key)) {
                  for (JsonElement e : o.getAsJsonArray(key)) {
                     mixins.add(e.getAsString());
                  }
               }
            }
            JsonObject inj = o.has("injectors") ? o.getAsJsonObject("injectors") : new JsonObject();
            out.add(new Config(p.getFileName().toString(), o.get("package").getAsString(), o.has("plugin") ? o.get("plugin").getAsString() : null,
               inj.has("defaultRequire") ? inj.get("defaultRequire").getAsInt() : 0, mixins));
         }
      }
      return out;
   }

   static ClassNode read(String internalName, int flags) throws IOException {
      try (InputStream in = MixinInjectionPointsTest.class.getClassLoader().getResourceAsStream(internalName + ".class")) {
         if (in == null) {
            return null;
         }
         ClassNode cn = new ClassNode();
         new ClassReader(in).accept(cn, flags);
         return cn;
      }
   }

   // the public injector annotations, read from the libraries' own @InjectionInfo.AnnotationType declarations (Mixin + MixinExtras);
   // MixinExtras' internal wrappers (impl/ and wrapper/ packages) are produced by its transformer, never written in a mixin
   static Set<String> injectorKinds() throws Exception {
      Set<String> out = new TreeSet<>();
      for (String anchor : new String[]{"org/spongepowered/asm/mixin/injection/struct/InjectionInfo.class",
         "com/llamalad7/mixinextras/injector/ModifyExpressionValue.class"}) {
         URL url = MixinInjectionPointsTest.class.getClassLoader().getResource(anchor);
         assertTrue(url != null && "jar".equals(url.getProtocol()), anchor + " not in a jar on the test classpath: " + url);
         JarURLConnection conn = (JarURLConnection) url.openConnection();
         conn.setUseCaches(false);
         try (JarFile jar = conn.getJarFile()) {
            Enumeration<JarEntry> entries = jar.entries();
            while (entries.hasMoreElements()) {
               JarEntry e = entries.nextElement();
               if (!e.getName().endsWith(".class") || e.getName().startsWith("META-INF/")) {
                  continue;
               }
               ClassNode cn = new ClassNode();
               try (InputStream in = jar.getInputStream(e)) {
                  new ClassReader(in).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
               }
               if (cn.visibleAnnotations == null) {
                  continue;
               }
               for (AnnotationNode a : cn.visibleAnnotations) {
                  if (ANNOTATION_TYPE.equals(a.desc) && value(a, "value") instanceof Type t) {
                     String d = t.getDescriptor();
                     if (!d.contains("/impl/") && !d.contains("/wrapper/")) {
                        out.add(d);
                     }
                  }
               }
            }
         }
      }
      return out;
   }

   @Test
   void everyConfigIsListedAndAuditedByMixinAuditPlugin() throws Exception {
      JsonArray listed = JsonParser.parseString(Files.readString(Path.of("src/resources/fabric.mod.json"), StandardCharsets.UTF_8))
         .getAsJsonObject().getAsJsonArray("mixins");
      Set<String> inModJson = new TreeSet<>();
      for (JsonElement e : listed) {
         inModJson.add(e.getAsString());
      }
      Set<String> onDisk = new TreeSet<>();
      List<String> unaudited = new ArrayList<>();
      for (Config c : configs()) {
         onDisk.add(c.file());
         // delta-audit port: main has no MixinAuditPlugin; its runtime audit is reached only from a plugin's postApply calling
         // MixinGate.report (bytecode check), so that is what "audited" means here
         if (c.plugin() == null) {
            unaudited.add(c.file() + " (no plugin)");
         } else if (!postApplyReportsToMixinGate(c.plugin())) {
            unaudited.add(c.file() + " (" + c.plugin() + ".postApply never calls MixinGate.report)");
         }
      }
      assertEquals(onDisk, inModJson, "fabric.mod.json mixins vs src/resources/*.mixins.json");
      assertTrue(unaudited.isEmpty(), "configs whose handlers the runtime audit never sees: " + unaudited);
   }

   private static boolean postApplyReportsToMixinGate(String plugin) throws IOException {
      ClassNode cn = read(plugin.replace('.', '/'), ClassReader.SKIP_FRAMES);
      if (cn == null) {
         return false;
      }
      for (MethodNode m : cn.methods) {
         if (m.name.equals("postApply")) {
            for (AbstractInsnNode insn : m.instructions) {
               if (insn instanceof MethodInsnNode mi && mi.owner.equals("io/github/aeterna/MixinGate") && mi.name.equals("report")) {
                  return true;
               }
            }
         }
      }
      return false;
   }

   // ---- delta-audit port: the helpers away-1210's MixinGate exposed (value / injector / need), absent on main
   static Object value(AnnotationNode a, String key) {
      if (a.values != null) {
         for (int i = 0; i + 1 < a.values.size(); i += 2) {
            if (key.equals(a.values.get(i))) {
               return a.values.get(i + 1);
            }
         }
      }
      return null;
   }

   static AnnotationNode injector(MethodNode m, Set<String> injectorDescs) {
      for (List<AnnotationNode> list : java.util.Arrays.asList(m.visibleAnnotations, m.invisibleAnnotations)) {
         if (list != null) {
            for (AnnotationNode a : list) {
               if (injectorDescs.contains(a.desc)) {
                  return a;
               }
            }
         }
      }
      return null;
   }

   // fewest injections a handler accepts on one target: Mixin's expect (default 1; 0 = may miss) and require (hard minimum, -1 = unset)
   static int need(int require, int expect) {
      return Math.max(require < 0 ? 0 : require, expect < 0 ? 1 : expect);
   }

   @Test
   void injectorKindsComeFromTheLibraries() throws Exception {
      Set<String> kinds = injectorKinds();
      System.out.println("[MixinInjectionPointsTest] injector kinds " + kinds.size() + ": " + kinds);
      assertTrue(kinds.contains("Lorg/spongepowered/asm/mixin/injection/Inject;"));
      assertTrue(kinds.contains("Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;"));
      assertTrue(kinds.contains("Lcom/llamalad7/mixinextras/injector/wrapmethod/WrapMethod;"));
   }

   @Test
   void everyHandlerResolvesToEnoughInjectionPoints() throws Exception {
      Set<String> kinds = injectorKinds();
      List<String> failures = new ArrayList<>();
      List<String> unresolvable = new ArrayList<>();
      int handlers = 0;
      int pairs = 0;
      for (Config c : configs()) {
         for (String simple : c.mixins()) {
            String mixinName = (c.pkg() + "." + simple).replace('.', '/');
            ClassNode mixin = read(mixinName, ClassReader.SKIP_CODE | ClassReader.SKIP_FRAMES);
            if (mixin == null) {
               failures.add(c.file() + ": mixin class " + mixinName + " not found");
               continue;
            }
            boolean pseudo = has(mixin.invisibleAnnotations, PSEUDO) || has(mixin.visibleAnnotations, PSEUDO);
            List<String> targets = targets(mixin);
            Set<String> names = new HashSet<>();
            List<MethodNode> injectors = new ArrayList<>();
            for (MethodNode h : mixin.methods) {
               AnnotationNode a = injector(h, kinds);
               if (a == null) {
                  continue;
               }
               injectors.add(h);
               // the runtime audit maps merged methods to handlers by name
               if (!names.add(h.name)) {
                  failures.add(mixinName + ": two injector handlers named " + h.name + " (the audit could not tell them apart)");
               }
               int require = value(a, "require") instanceof Integer r ? r : -1;
               int expect = value(a, "expect") instanceof Integer e ? e : -1;
               if (expect == 0 && require != 0 && c.defaultRequire() > 0) {
                  failures.add(mixinName + "." + h.name + ": expect = 0 in a defaultRequire " + c.defaultRequire() + " config needs require = 0");
               }
            }
            for (String target : targets) {
               ClassNode tc = read(target, ClassReader.SKIP_FRAMES);
               if (tc == null) {
                  boolean ours = OURS.stream().anyMatch(target::startsWith) || MUST_RESOLVE.stream().anyMatch(target::startsWith);
                  if (pseudo && !ours) {
                     unresolvable.add(mixinName + " -> " + target);
                  } else {
                     failures.add(mixinName + ": target " + target + " not on the classpath" + (pseudo ? "" : " (not @Pseudo)"));
                  }
                  continue;
               }
               pairs++;
               for (MethodNode h : injectors) {
                  handlers++;
                  AnnotationNode a = injector(h, kinds);
                  String where = mixinName + "." + h.name + " -> " + target;
                  try {
                     int need = need(value(a, "require") instanceof Integer r ? r : -1,
                        value(a, "expect") instanceof Integer e ? e : -1);
                     int points = points(tc, h, a, where, failures);
                     if (points < Math.max(1, need)) {
                        failures.add(where + ": " + points + " injection points, needs " + Math.max(1, need));
                     }
                  } catch (Unsupported u) {
                     failures.add(where + ": " + u.getMessage());
                  }
               }
            }
         }
      }
      System.out.println("[MixinInjectionPointsTest] handlers=" + handlers + " mixin-target pairs=" + pairs + " failures=" + failures.size());
      System.out.println("[MixinInjectionPointsTest] @Pseudo targets not on the test classpath (not checked here, audited in game): " + unresolvable);
      assertTrue(handlers > 0);
      assertTrue(failures.isEmpty(), failures.size() + " handler problems:\n  " + String.join("\n  ", failures));
   }

   static class Unsupported extends Exception {
      Unsupported(String what) {
         super("unsupported by this test, extend it: " + what);
      }
   }

   // an implicit ModifyVariable discriminator without exactly one candidate: an error at HEAD, a non-match at a STORE/LOAD candidate
   static final class ImplicitMiss extends Unsupported {
      ImplicitMiss(String what) {
         super(what);
      }
   }

   private static boolean has(List<AnnotationNode> list, String desc) {
      if (list != null) {
         for (AnnotationNode a : list) {
            if (desc.equals(a.desc)) {
               return true;
            }
         }
      }
      return false;
   }

   private static List<String> targets(ClassNode mixin) {
      List<String> out = new ArrayList<>();
      AnnotationNode m = null;
      if (mixin.invisibleAnnotations != null) {
         for (AnnotationNode a : mixin.invisibleAnnotations) {
            if (MIXIN.equals(a.desc)) {
               m = a;
            }
         }
      }
      if (m == null && mixin.visibleAnnotations != null) {
         for (AnnotationNode a : mixin.visibleAnnotations) {
            if (MIXIN.equals(a.desc)) {
               m = a;
            }
         }
      }
      if (m == null) {
         return out;
      }
      if (value(m, "value") instanceof List<?> types) {
         for (Object t : types) {
            out.add(((Type) t).getInternalName());
         }
      }
      if (value(m, "targets") instanceof List<?> names) {
         for (Object n : names) {
            out.add(((String) n).replace('.', '/'));
         }
      }
      return out;
   }

   @SuppressWarnings("unchecked")
   private static List<Object> list(Object v) {
      if (v == null) {
         return List.of();
      }
      return v instanceof List<?> l ? (List<Object>) l : List.of(v);
   }

   private static String str(AnnotationNode a, String key, String def) {
      Object v = value(a, key);
      if (v instanceof String[] e) {
         return e[1];
      }
      return v instanceof String s ? s : def;
   }

   private static int integer(AnnotationNode a, String key, int def) {
      return value(a, key) instanceof Integer i ? i : def;
   }

   // ----------------------------------------------------------------------------------------------------- target method selection

   private static int points(ClassNode tc, MethodNode h, AnnotationNode a, String where, List<String> failures) throws Unsupported {
      List<Object> selectors = list(value(a, "method"));
      if (selectors.isEmpty()) {
         throw new Unsupported("handler without method selectors");
      }
      int total = 0;
      for (Object s : selectors) {
         List<MethodNode> methods = select(tc, (String) s, (h.access & Opcodes.ACC_STATIC) != 0);
         if (methods.isEmpty()) {
            failures.add(where + ": selector \"" + s + "\" matches no method");
            continue;
         }
         for (MethodNode m : methods) {
            total += pointsIn(tc, m, h, a);
         }
      }
      return total;
   }

   static List<MethodNode> select(ClassNode tc, String selector, boolean staticHandler) throws Unsupported {
      List<MethodNode> out = new ArrayList<>();
      if (selector.startsWith("/")) {
         if (selector.length() < 2 || !selector.endsWith("/")) {
            throw new Unsupported("selector " + selector);
         }
         Pattern p = Pattern.compile(selector.substring(1, selector.length() - 1));
         for (MethodNode m : tc.methods) {
            if (p.matcher(m.name).find() && (staticHandler || (m.access & Opcodes.ACC_STATIC) == 0)) {
               out.add(m);
            }
         }
         return out;
      }
      String[] ond = member(selector);
      if (ond[1].isEmpty() || ond[1].matches(".*[{}*+=/ ].*")) {
         throw new Unsupported("selector " + selector);
      }
      if (ond[0] != null && !ond[0].equals(tc.name)) {
         return out;
      }
      for (MethodNode m : tc.methods) {
         if (m.name.equals(ond[1]) && (ond[2] == null || ond[2].equals(m.desc))) {
            out.add(m);
            break;
         }
      }
      return out;
   }

   // "Lowner;name(desc)ret" / "Lowner;name:desc" / "name(desc)" / "name" -> {owner|null, name, desc|null}
   static String[] member(String s) {
      String owner = null;
      String rest = s;
      if (rest.startsWith("L") && rest.indexOf(';') > 0 && (rest.indexOf('(') < 0 || rest.indexOf(';') < rest.indexOf('('))) {
         owner = rest.substring(1, rest.indexOf(';'));
         rest = rest.substring(rest.indexOf(';') + 1);
      }
      int paren = rest.indexOf('(');
      int colon = rest.indexOf(':');
      if (paren >= 0) {
         return new String[]{owner, rest.substring(0, paren), rest.substring(paren)};
      }
      if (colon >= 0) {
         return new String[]{owner, rest.substring(0, colon), rest.substring(colon + 1)};
      }
      return new String[]{owner, rest, null};
   }

   // ----------------------------------------------------------------------------------------------------------- injection points

   private static int pointsIn(ClassNode tc, MethodNode m, MethodNode h, AnnotationNode a) throws Unsupported {
      String kind = a.desc.substring(a.desc.lastIndexOf('/') + 1, a.desc.length() - 1);
      if (m.instructions.size() == 0) {
         throw new Unsupported("abstract/native target " + m.name + m.desc);
      }
      AbstractInsnNode[] insns = m.instructions.toArray();
      int[] range = slice(m, insns, a);
      if (range == null) {
         return 0;
      }
      if ("WrapMethod".equals(kind)) {
         return 1;
      }
      List<Object> ats = list(value(a, "at"));
      if (ats.isEmpty()) {
         if (!"ModifyConstant".equals(kind)) {
            throw new Unsupported(kind + " without at");
         }
         int n = 0;
         List<Object> constants = list(value(a, "constant"));
         if (constants.isEmpty()) {
            throw new Unsupported("ModifyConstant without constant");
         }
         for (Object c : constants) {
            n += constants(insns, range, (AnnotationNode) c);
         }
         return n;
      }
      int n = 0;
      for (Object at : ats) {
         AnnotationNode at1 = (AnnotationNode) at;
         if (!str(at1, "slice", "").isEmpty()) {
            throw new Unsupported("@At(slice = id)");
         }
         n += at(tc, m, insns, range, at1, h, a, kind);
      }
      return n;
   }

   // the handler's @Slice (single, default id) as an inclusive instruction range; null = a bound matched nothing
   private static int[] slice(MethodNode m, AbstractInsnNode[] insns, AnnotationNode a) throws Unsupported {
      List<Object> slices = list(value(a, "slice"));
      if (slices.isEmpty()) {
         return new int[]{0, insns.length - 1};
      }
      if (slices.size() > 1) {
         throw new Unsupported("several slices");
      }
      AnnotationNode s = (AnnotationNode) slices.get(0);
      if (!str(s, "id", "").isEmpty()) {
         throw new Unsupported("slice id");
      }
      int from = 0;
      int to = insns.length - 1;
      int[] all = {0, insns.length - 1};
      if (value(s, "from") instanceof AnnotationNode f) {
         List<Integer> hits = matches(m, insns, all, f);
         if (hits.isEmpty()) {
            return null;
         }
         from = hits.get(0);
      }
      if (value(s, "to") instanceof AnnotationNode t) {
         List<Integer> hits = matches(m, insns, all, t);
         if (hits.isEmpty()) {
            return null;
         }
         to = hits.get(hits.size() - 1);
      }
      return new int[]{from, to};
   }

   private static int at(ClassNode tc, MethodNode m, AbstractInsnNode[] insns, int[] range, AnnotationNode at, MethodNode h, AnnotationNode a,
      String kind) throws Unsupported {
      String value = str(at, "value", "");
      if ("HEAD".equals(value) && "ModifyVariable".equals(kind)) {
         return headLocal(m, h, a) >= 0 ? 1 : 0;
      }
      if ("STORE".equals(value) || "LOAD".equals(value)) {
         if (!"ModifyVariable".equals(kind)) {
            throw new Unsupported(value + " on " + kind);
         }
         return ordinal(storeLoad(m, insns, range, h, a, "STORE".equals(value)), integer(at, "ordinal", -1));
      }
      return matches(m, insns, range, at).size();
   }

   private static int ordinal(int count, int ordinal) {
      return ordinal < 0 ? count : count > ordinal ? 1 : 0;
   }

   // indices of the instructions one @At selects (ordinal applied)
   private static List<Integer> matches(MethodNode m, AbstractInsnNode[] insns, int[] range, AnnotationNode at) throws Unsupported {
      String value = str(at, "value", "");
      String target = str(at, "target", null);
      int ordinal = integer(at, "ordinal", -1);
      int opcode = integer(at, "opcode", -1);
      List<Integer> hits = new ArrayList<>();
      switch (value) {
         case "HEAD" -> hits.add(range[0]);
         case "RETURN", "TAIL" -> {
            for (int i = range[0]; i <= range[1]; i++) {
               int op = insns[i].getOpcode();
               if (op >= Opcodes.IRETURN && op <= Opcodes.RETURN) {
                  hits.add(i);
               }
            }
            if ("TAIL".equals(value) && !hits.isEmpty()) {
               hits = List.of(hits.get(hits.size() - 1));
            }
         }
         case "INVOKE", "INVOKE_ASSIGN" -> {
            if (target == null) {
               throw new Unsupported("@At(" + value + ") without target");
            }
            String[] t = member(target);
            for (int i = range[0]; i <= range[1]; i++) {
               if (insns[i] instanceof MethodInsnNode mi && (t[0] == null || t[0].equals(mi.owner)) && t[1].equals(mi.name)
                  && (t[2] == null || t[2].equals(mi.desc))) {
                  hits.add(i);
               }
            }
         }
         case "FIELD" -> {
            if (target == null) {
               throw new Unsupported("@At(FIELD) without target");
            }
            String[] t = member(target);
            for (int i = range[0]; i <= range[1]; i++) {
               if (insns[i] instanceof FieldInsnNode fi && (t[0] == null || t[0].equals(fi.owner)) && t[1].equals(fi.name)
                  && (t[2] == null || t[2].equals(fi.desc)) && (opcode < 0 || opcode == fi.getOpcode())) {
                  hits.add(i);
               }
            }
         }
         case "NEW" -> {
            if (target == null) {
               throw new Unsupported("@At(NEW) without target");
            }
            String type = target;
            String initDesc = null;
            if (type.startsWith("(")) {
               initDesc = type.substring(0, type.indexOf(')') + 1) + "V";
               type = type.substring(type.indexOf(')') + 1);
            }
            if (type.startsWith("L") && type.endsWith(";")) {
               type = type.substring(1, type.length() - 1);
            }
            type = type.replace('.', '/');
            for (int i = range[0]; i <= range[1]; i++) {
               if (insns[i] instanceof TypeInsnNode ti && ti.getOpcode() == Opcodes.NEW && ti.desc.equals(type)
                  && (initDesc == null || initDesc.equals(initFor(insns, i, type)))) {
                  hits.add(i);
               }
            }
         }
         default -> throw new Unsupported("@At(\"" + value + "\")");
      }
      if (ordinal >= 0) {
         return hits.size() > ordinal ? List.of(hits.get(ordinal)) : List.of();
      }
      return hits;
   }

   // descriptor of the <init> call that consumes the NEW at index i (nested NEWs of the same type skipped, as Mixin's findInitNodeFor)
   private static String initFor(AbstractInsnNode[] insns, int i, String type) {
      int depth = 0;
      for (int k = i + 1; k < insns.length; k++) {
         if (insns[k] instanceof TypeInsnNode ti && ti.getOpcode() == Opcodes.NEW && ti.desc.equals(type)) {
            depth++;
         } else if (insns[k] instanceof MethodInsnNode mi && mi.getOpcode() == Opcodes.INVOKESPECIAL && "<init>".equals(mi.name)
            && mi.owner.equals(type)) {
            if (depth == 0) {
               return mi.desc;
            }
            depth--;
         }
      }
      return null;
   }

   private static int constants(AbstractInsnNode[] insns, int[] range, AnnotationNode c) throws Unsupported {
      if (c.values == null || c.values.size() != 2 || !"intValue".equals(c.values.get(0))) {
         throw new Unsupported("@Constant other than a lone intValue: " + c.values);
      }
      int want = (Integer) c.values.get(1);
      int n = 0;
      for (int i = range[0]; i <= range[1]; i++) {
         AbstractInsnNode insn = insns[i];
         int op = insn.getOpcode();
         Integer v = null;
         if (op >= Opcodes.ICONST_M1 && op <= Opcodes.ICONST_5) {
            v = op - Opcodes.ICONST_0;
         } else if ((op == Opcodes.BIPUSH || op == Opcodes.SIPUSH) && insn instanceof IntInsnNode ii) {
            v = ii.operand;
         } else if (insn instanceof LdcInsnNode ldc && ldc.cst instanceof Integer x) {
            v = x;
         }
         if (v != null && v == want) {
            n++;
         }
      }
      return n;
   }

   // ------------------------------------------------------------------------------------------------- ModifyVariable discriminators

   record Local(int slot, String name, String desc) {
   }

   private static List<Local> args(MethodNode m) {
      List<Local> out = new ArrayList<>();
      int slot = (m.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
      for (Type t : Type.getArgumentTypes(m.desc)) {
         out.add(new Local(slot, null, t.getDescriptor()));
         slot += t.getSize();
      }
      return out;
   }

   // locals in scope at instruction index i (LVT), "this" excluded
   private static List<Local> scope(MethodNode m, int i) throws Unsupported {
      if (m.localVariables == null || m.localVariables.isEmpty()) {
         throw new Unsupported("target " + m.name + m.desc + " has no local variable table to check a discriminator against");
      }
      int base = (m.access & Opcodes.ACC_STATIC) != 0 ? 0 : 1;
      List<Local> out = new ArrayList<>();
      for (LocalVariableNode lv : m.localVariables) {
         int start = m.instructions.indexOf(lv.start);
         int end = m.instructions.indexOf(lv.end);
         if (lv.index >= base && start <= i && i < end) {
            out.add(new Local(lv.index, lv.name, lv.desc));
         }
      }
      out.sort((x, y) -> Integer.compare(x.slot(), y.slot()));
      return out;
   }

   // the slot the handler's discriminator picks among candidates (-1 = none); an implicit discriminator needs exactly one candidate
   private static int pick(List<Local> candidates, MethodNode h, AnnotationNode a) throws Unsupported {
      String type = Type.getReturnType(h.desc).getDescriptor();
      List<Local> typed = new ArrayList<>();
      for (Local l : candidates) {
         if (l.desc().equals(type)) {
            typed.add(l);
         }
      }
      int index = integer(a, "index", -1);
      int ordinal = integer(a, "ordinal", -1);
      List<Object> names = list(value(a, "name"));
      if (index >= 0) {
         return index;
      }
      if (!names.isEmpty()) {
         for (Local l : typed) {
            if (names.contains(l.name())) {
               return l.slot();
            }
         }
         return -1;
      }
      if (ordinal >= 0) {
         return ordinal < typed.size() ? typed.get(ordinal).slot() : -1;
      }
      if (typed.size() != 1) {
         throw new ImplicitMiss("implicit discriminator finds " + typed.size() + " locals of " + type + " (Mixin fails: exactly one)");
      }
      return typed.get(0).slot();
   }

   private static int headLocal(MethodNode m, MethodNode h, AnnotationNode a) throws Unsupported {
      return pick(args(m), h, a);
   }

   private static int storeLoad(MethodNode m, AbstractInsnNode[] insns, int[] range, MethodNode h, AnnotationNode a, boolean store)
      throws Unsupported {
      Type type = Type.getReturnType(h.desc);
      int opcode = type.getOpcode(store ? Opcodes.ISTORE : Opcodes.ILOAD);
      boolean argsOnly = Boolean.TRUE.equals(value(a, "argsOnly"));
      int n = 0;
      for (int i = range[0]; i <= range[1]; i++) {
         if (insns[i] instanceof VarInsnNode v && v.getOpcode() == opcode) {
            // AfterStoreLocal reads the locals at the instruction after the store; BeforeLoadLocal at the load
            List<Local> candidates = argsOnly ? args(m) : scope(m, store ? i + 1 : i);
            int slot;
            try {
               slot = pick(candidates, h, a);
            } catch (ImplicitMiss miss) {
               // BeforeLoadLocal$SearchState.check catches InvalidImplicitDiscriminatorException per candidate instruction and moves on
               // (javap, Mixin 0.8.7): a store/load where the type isn't uniquely in scope is not a match, not a failure
               continue;
            }
            if (slot == v.var) {
               n++;
            }
         }
      }
      return n;
   }
}
