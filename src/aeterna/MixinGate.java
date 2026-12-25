package io.github.aeterna;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.MixinEnvironment;
import org.spongepowered.asm.mixin.injection.struct.InjectionInfo;
import org.spongepowered.asm.mixin.transformer.IMixinTransformer;
import org.spongepowered.asm.mixin.transformer.ext.Extensions;
import org.spongepowered.asm.mixin.transformer.ext.IExtension;
import org.spongepowered.asm.mixin.transformer.ext.IExtensionRegistry;
import org.spongepowered.asm.mixin.transformer.ext.ITargetClassContext;

// Mixin-time code (no game classes): the Sodium range every Sodium mixin was checked against (0.9.3 and 0.9.4 are byte-identical for
// every target), and the injection audit. Every injector handler of every EngineerClient mixin is counted on the FINAL target class,
// after MixinExtras' late injectors (WrapOperation, ModifyExpressionValue, WrapWithCondition, sugar) have run: Mixin hands the finished
// ClassNode to every extension's export() (MixinProcessor.applyMixins, after TargetClassContext.postApply). A handler the target calls
// fewer times than it needs is [MIXIN][MISSED] (ERROR log, Hook Engine HUD, /aeterna prof "mixinAudit"). A handler may miss only when
// its own annotation says so (expect = 0): that is the one place the allowance is declared.
public final class MixinGate {
   private MixinGate() {}

   public static final Logger LOG = LoggerFactory.getLogger("EngineerClient/Mixin");
   public static final String SODIUM_RANGE = ">=0.9.3 <0.10";

   public static boolean hasSodium() {
      return Sodium.PRESENT;
   }

   public static boolean sodiumOk() {
      return Sodium.OK;
   }

   private static final class Sodium {
      static final boolean PRESENT = FabricLoader.getInstance().isModLoaded("sodium");
      static final boolean OK = PRESENT && sodiumInRange();
   }

   private static boolean sodiumInRange() {
      ModContainer sodium = FabricLoader.getInstance().getModContainer("sodium").orElse(null);
      if (sodium == null) {
         return false;
      }
      boolean ok = inRange(sodium.getMetadata().getVersion().getFriendlyString());
      if (!ok) {
         LOG.warn("[MIXIN][SODIUM] version {} is outside {}: every Sodium hook is off (chunk build, culling, terrain draw, buffer pools)",
            sodium.getMetadata().getVersion().getFriendlyString(), SODIUM_RANGE);
      }
      return ok;
   }

   public static boolean inRange(String version) {
      try {
         return VersionPredicate.parse(SODIUM_RANGE).test(net.fabricmc.loader.api.Version.parse(version));
      } catch (Exception e) {
         return false;
      }
   }

   // ------------------------------------------------------------------------------------------------------------ injection audit

   static final String MERGED = "Lorg/spongepowered/asm/mixin/transformer/meta/MixinMerged;";
   // MixinExtras sugar that needs a handler bridge (SugarWrapperImpl.prepareHandler -> HandlerInfo.transformHandler) copies the merged
   // handler to "<name>$mixinextras$bridge[$n]": the injection site calls the bridge, the bridge calls the handler
   static final String SUGAR_BRIDGE = "$mixinextras$bridge";

   // one injector handler as written in the mixin's class file
   static final class Handler {
      final String name;
      final String kind;
      final int need;
      final String where;

      Handler(String name, String kind, int need, String where) {
         this.name = name;
         this.kind = kind;
         this.need = need;
         this.where = where;
      }
   }

   // the mixins applied to one target class, waiting for its final ClassNode
   static final class Pending {
      final String target;
      final ArrayList<String> mixins = new ArrayList<>(4);

      Pending(String target) {
         this.target = target;
      }
   }

   // one handler on one target: calls = injection sites in the final class, merged = methods merged for it (handler + sugar bridges)
   static final class Verdict {
      final String mixin;
      final Handler handler;
      final int calls;
      final int merged;

      Verdict(String mixin, Handler handler, int calls, int merged) {
         this.mixin = mixin;
         this.handler = handler;
         this.calls = calls;
         this.merged = merged;
      }

      boolean missed() {
         return this.calls < this.handler.need;
      }

      boolean mayMissHit() {
         return this.handler.need == 0 && this.calls == 0;
      }
   }

   private static final class Audit implements IExtension {
      @Override
      public boolean checkActive(MixinEnvironment environment) {
         return true;
      }

      @Override
      public void preApply(ITargetClassContext context) {
      }

      @Override
      public void postApply(ITargetClassContext context) {
      }

      @Override
      public void export(MixinEnvironment env, String name, boolean force, ClassNode classNode) {
         exported(classNode);
      }
   }

   private static final ConcurrentHashMap<ClassNode, Pending> PENDING = new ConcurrentHashMap<>();
   private static final ConcurrentHashMap<String, Handler[]> MODELS = new ConcurrentHashMap<>();
   private static final AtomicInteger CLASSES = new AtomicInteger();
   private static final AtomicInteger PAIRS = new AtomicInteger();
   private static final AtomicInteger HANDLERS = new AtomicInteger();
   private static final AtomicInteger OK = new AtomicInteger();
   private static final AtomicLong CALLS = new AtomicLong();
   private static final AtomicLong AUDIT_NS = new AtomicLong();
   private static final CopyOnWriteArrayList<String> MISSED = new CopyOnWriteArrayList<>();
   private static final CopyOnWriteArrayList<String> MAY_MISS = new CopyOnWriteArrayList<>();
   private static final CopyOnWriteArrayList<String> SKIPPED = new CopyOnWriteArrayList<>();
   private static final CopyOnWriteArrayList<String> ERRORS = new CopyOnWriteArrayList<>();
   private static volatile long maxClassNs;
   private static volatile String maxClass = "";
   private static volatile int injectorKinds;
   private static volatile String state = "not installed (no EngineerClient mixin config selected)";
   private static boolean installAttempted;
   // set once the Audit extension is registered; until then (or if it never registers) applied pairs are counted, never held:
   // there is no early (pre-late-injector) fallback check, it reported false misses
   private static volatile boolean on;
   private static final AtomicInteger UNAUDITED_OFF = new AtomicInteger();

   // MixinAuditPlugin.onLoad (MixinConfig.onSelect, inside MixinProcessor.select): registered before Extensions.select rebuilds the
   // active list for the same select, so the audit sees the first transformed class. Idempotent: every config calls it.
   public static synchronized void install() {
      if (installAttempted) {
         return;
      }
      installAttempted = true;
      try {
         // the audit runs inside Mixin's processor lock: loading a class of this jar there could deadlock against a thread that holds
         // that class's loading lock and waits for the processor, so every class the audit touches is loaded now
         Class<?>[] preload = {Audit.class, Handler.class, Pending.class, Verdict.class, Handler[].class, Verdict[].class, Handler[][].class,
            Verdict[][].class};
         Object transformer = MixinEnvironment.getCurrentEnvironment().getActiveTransformer();
         if (!(transformer instanceof IMixinTransformer mt)) {
            off("no active Mixin transformer (" + transformer + ")");
            return;
         }
         IExtensionRegistry registry = mt.getExtensions();
         if (!(registry instanceof Extensions extensions)) {
            off("extension registry is " + registry);
            return;
         }
         extensions.add(new Audit());
         state = "on";
         on = true;
         LOG.info("[MIXIN][AUDIT-ON] classes preloaded={}: every injector handler is counted on the final target class", preload.length);
      } catch (Throwable t) {
         off(t.toString());
      }
   }

   private static void off(String why) {
      state = "OFF: " + why;
      LOG.error("[MIXIN][AUDIT-OFF] {} -> no handler of any EngineerClient mixin is checked this session", why);
   }

   // MixinAuditPlugin.postApply: mixinClassName was applied to targetClass, the node every later injector and export() see
   static void applied(String targetClassName, ClassNode targetClass, String mixinClassName) {
      if (!on) {
         UNAUDITED_OFF.incrementAndGet();
         return;
      }
      try {
         Pending p = PENDING.get(targetClass);
         if (p == null) {
            Pending fresh = new Pending(targetClassName);
            p = PENDING.putIfAbsent(targetClass, fresh);
            if (p == null) {
               p = fresh;
            }
         }
         p.mixins.add(mixinClassName);
      } catch (Throwable t) {
         error("record " + mixinClassName + " -> " + targetClassName, t);
      }
   }

   // a config plugin decided not to apply a mixin (unexpected = a gate that should not have tripped, logged as WARN)
   public static void skipped(String mixinClassName, String targetClassName, String reason, boolean unexpected) {
      String line = simple(mixinClassName) + " -> " + simple(targetClassName) + " (" + reason + ")";
      SKIPPED.add(line);
      if (unexpected) {
         LOG.warn("[MIXIN][SKIPPED] mixin={} target={} reason={}", mixinClassName, targetClassName, reason);
      } else {
         LOG.info("[MIXIN][SKIPPED] mixin={} target={} reason={}", mixinClassName, targetClassName, reason);
      }
   }

   // export() of every transformed class; classes no EngineerClient mixin touched return at the map lookup
   static void exported(ClassNode node) {
      Pending p = PENDING.remove(node);
      if (p == null) {
         return;
      }
      long t0 = System.nanoTime();
      try {
         String[] mixins = p.mixins.toArray(new String[0]);
         Handler[][] handlers = new Handler[mixins.length][];
         for (int i = 0; i < mixins.length; i++) {
            handlers[i] = model(mixins[i]);
         }
         record(p.target, audit(node, mixins, handlers));
      } catch (Throwable t) {
         error("audit " + p.target, t);
      }
      long dt = System.nanoTime() - t0;
      AUDIT_NS.addAndGet(dt);
      if (dt > maxClassNs) {
         maxClassNs = dt;
         maxClass = p.target;
      }
   }

   private static Handler[] model(String mixin) {
      Handler[] m = MODELS.get(mixin);
      if (m != null) {
         return m;
      }
      m = new Handler[0];
      // the class file as written: getClassNode(0) of the IMixinInfo already has sugar handlers' annotations wrapped by MixinExtras
      try (InputStream in = MixinGate.class.getClassLoader().getResourceAsStream(mixin.replace('.', '/') + ".class")) {
         if (in == null) {
            error("no class file for " + mixin, null);
         } else {
            ClassNode cn = new ClassNode();
            new ClassReader(in).accept(cn, ClassReader.SKIP_CODE | ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
            m = handlers(cn, registeredInjectors());
         }
      } catch (Throwable t) {
         error("read " + mixin, t);
      }
      MODELS.put(mixin, m);
      return m;
   }

   // injector annotation descriptors from Mixin's own registry: core injectors plus every MixinExtras injector registered at bootstrap
   private static Set<String> registeredInjectors() {
      Set<String> out = new HashSet<>();
      for (Class<? extends java.lang.annotation.Annotation> c : InjectionInfo.getRegisteredAnnotations()) {
         out.add(Type.getDescriptor(c));
      }
      injectorKinds = out.size();
      return out;
   }

   static Handler[] handlers(ClassNode mixin, Set<String> injectorDescs) {
      ArrayList<Handler> out = new ArrayList<>();
      for (MethodNode m : mixin.methods) {
         AnnotationNode a = injector(m, injectorDescs);
         if (a == null) {
            continue;
         }
         Object require = value(a, "require");
         Object expect = value(a, "expect");
         out.add(new Handler(m.name, a.desc.substring(a.desc.lastIndexOf('/') + 1, a.desc.length() - 1),
            need(require instanceof Integer r ? r : -1, expect instanceof Integer e ? e : -1), render(a)));
      }
      return out.toArray(new Handler[0]);
   }

   // fewest injections a handler accepts on one target: Mixin's expect (default 1; 0 = may miss) and require (hard minimum, -1 = unset).
   // MixinInjectionPointsTest checks every handler against the same rule.
   public static int need(int require, int expect) {
      return Math.max(require < 0 ? 0 : require, expect < 0 ? 1 : expect);
   }

   static @Nullable AnnotationNode injector(MethodNode m, Set<String> injectorDescs) {
      AnnotationNode a = find(m.visibleAnnotations, injectorDescs);
      return a != null ? a : find(m.invisibleAnnotations, injectorDescs);
   }

   private static @Nullable AnnotationNode find(@Nullable List<AnnotationNode> list, Set<String> descs) {
      if (list != null) {
         for (AnnotationNode a : list) {
            if (descs.contains(a.desc)) {
               return a;
            }
         }
      }
      return null;
   }

   static @Nullable Object value(AnnotationNode a, String key) {
      if (a.values != null) {
         for (int i = 0; i + 1 < a.values.size(); i += 2) {
            if (key.equals(a.values.get(i))) {
               return a.values.get(i + 1);
            }
         }
      }
      return null;
   }

   // the annotation as written (selectors, injection points, slices, constants) for the log line
   private static String render(AnnotationNode a) {
      StringBuilder sb = new StringBuilder(96);
      appendValue(sb, a);
      return sb.toString();
   }

   private static void appendValue(StringBuilder sb, @Nullable Object v) {
      if (v instanceof AnnotationNode an) {
         sb.append('@').append(an.desc, an.desc.lastIndexOf('/') + 1, an.desc.length() - 1).append('(');
         if (an.values != null) {
            for (int i = 0; i + 1 < an.values.size(); i += 2) {
               if (i > 0) {
                  sb.append(", ");
               }
               sb.append(an.values.get(i)).append('=');
               appendValue(sb, an.values.get(i + 1));
            }
         }
         sb.append(')');
      } else if (v instanceof List<?> list) {
         sb.append('[');
         for (int i = 0; i < list.size(); i++) {
            if (i > 0) {
               sb.append(", ");
            }
            appendValue(sb, list.get(i));
         }
         sb.append(']');
      } else if (v instanceof String[] e && e.length == 2) {
         sb.append(e[1]);
      } else {
         sb.append(v);
      }
   }

   // per handler of each mixin: the calls the final class makes to the methods merged for it. A call from a method merged from the same
   // mixin is the sugar bridge (or the mixin calling its own handler), not an injection site.
   static Verdict[][] audit(ClassNode node, String[] mixins, Handler[][] handlers) {
      int[][] calls = new int[mixins.length][];
      int[][] merged = new int[mixins.length][];
      for (int i = 0; i < mixins.length; i++) {
         calls[i] = new int[handlers[i].length];
         merged[i] = new int[handlers[i].length];
      }
      int n = node.methods.size();
      String[] from = new String[n];
      // merged names carry Mixin's unique id (prefix$uid$modid$handler), so the name alone identifies the method
      Map<String, int[]> byName = new HashMap<>();
      for (int k = 0; k < n; k++) {
         MethodNode m = node.methods.get(k);
         String mixin = mergedFrom(m);
         from[k] = mixin;
         if (mixin == null) {
            continue;
         }
         int mi = indexOf(mixins, mixin);
         if (mi < 0) {
            continue;
         }
         int hi = handlerOf(handlers[mi], m.name);
         if (hi < 0) {
            continue;
         }
         merged[mi][hi]++;
         byName.put(m.name, new int[]{mi, hi});
      }
      if (!byName.isEmpty()) {
         for (int k = 0; k < n; k++) {
            for (AbstractInsnNode insn = node.methods.get(k).instructions.getFirst(); insn != null; insn = insn.getNext()) {
               if (insn instanceof MethodInsnNode call && call.owner.equals(node.name)) {
                  int[] h = byName.get(call.name);
                  if (h != null && !mixins[h[0]].equals(from[k])) {
                     calls[h[0]][h[1]]++;
                  }
               }
            }
         }
      }
      Verdict[][] out = new Verdict[mixins.length][];
      for (int i = 0; i < mixins.length; i++) {
         out[i] = new Verdict[handlers[i].length];
         for (int j = 0; j < handlers[i].length; j++) {
            out[i][j] = new Verdict(mixins[i], handlers[i][j], calls[i][j], merged[i][j]);
         }
      }
      return out;
   }

   static @Nullable String mergedFrom(MethodNode m) {
      if (m.visibleAnnotations != null) {
         for (AnnotationNode a : m.visibleAnnotations) {
            if (MERGED.equals(a.desc)) {
               Object mixin = value(a, "mixin");
               return mixin instanceof String s ? s : null;
            }
         }
      }
      return null;
   }

   private static int indexOf(String[] a, String s) {
      for (int i = 0; i < a.length; i++) {
         if (a[i].equals(s)) {
            return i;
         }
      }
      return -1;
   }

   // the handler a merged method belongs to: its name (minus a sugar-bridge suffix) is the handler's name or ends with "$" + it;
   // the longest handler name wins ("handler$x$mod$ec$foo" belongs to "ec$foo", not "foo")
   static int handlerOf(Handler[] hs, String mergedName) {
      int cut = mergedName.indexOf(SUGAR_BRIDGE);
      int end = cut >= 0 ? cut : mergedName.length();
      int best = -1;
      for (int i = 0; i < hs.length; i++) {
         String h = hs[i].name;
         int start = end - h.length();
         if (start < 0 || !mergedName.startsWith(h, start) || start > 0 && mergedName.charAt(start - 1) != '$') {
            continue;
         }
         if (best < 0 || h.length() > hs[best].name.length()) {
            best = i;
         }
      }
      return best;
   }

   private static void record(String target, Verdict[][] verdicts) {
      CLASSES.incrementAndGet();
      for (Verdict[] perMixin : verdicts) {
         if (perMixin.length == 0) {
            PAIRS.incrementAndGet();
            continue;
         }
         PAIRS.incrementAndGet();
         int total = 0;
         for (Verdict v : perMixin) {
            HANDLERS.incrementAndGet();
            CALLS.addAndGet(v.calls);
            total += v.calls;
            if (v.missed()) {
               MISSED.add(simple(v.mixin) + "." + v.handler.name + " -> " + simple(target) + " " + v.calls + "/" + v.handler.need);
               LOG.error("[MIXIN][MISSED] mixin={} target={} handler={} kind={} calls={} need={} merged={} {}", v.mixin, target, v.handler.name,
                  v.handler.kind, v.calls, v.handler.need, v.merged, v.handler.where);
            } else if (v.mayMissHit()) {
               MAY_MISS.add(simple(v.mixin) + "." + v.handler.name + " -> " + simple(target));
               LOG.info("[MIXIN][MAY-MISS] mixin={} target={} handler={} kind={} merged={} {}", v.mixin, target, v.handler.name, v.handler.kind,
                  v.merged, v.handler.where);
            } else {
               OK.incrementAndGet();
            }
         }
         LOG.info("[MIXIN][APPLIED] mixin={} target={} handlers={} calls={}", perMixin[0].mixin, target, perMixin.length, total);
      }
   }

   private static void error(String what, @Nullable Throwable t) {
      ERRORS.add(what + (t == null ? "" : ": " + t));
      if (t == null) {
         LOG.error("[MIXIN][AUDIT-ERROR] {}", what);
      } else {
         LOG.error("[MIXIN][AUDIT-ERROR] {}", what, t);
      }
   }

   private static String simple(String className) {
      int dot = Math.max(className.lastIndexOf('.'), className.lastIndexOf('/'));
      return dot < 0 ? className : className.substring(dot + 1);
   }

   // Hook Engine HUD: one summary line, then one line per missed handler (built on the HUD snapshot, not per frame)
   public static List<String> describeLines() {
      ArrayList<String> out = new ArrayList<>(2 + MISSED.size());
      String s = state;
      int missed = MISSED.size();
      int unaudited = PENDING.size();
      int errors = ERRORS.size();
      StringBuilder sb = new StringBuilder(160);
      sb.append(missed > 0 ? "MIXIN MISSED " + missed : "on".equals(s) ? "Mixin audit ok" : "MIXIN AUDIT " + s).append(" | ")
         .append(HANDLERS.get()).append(" handlers in ").append(CLASSES.get()).append(" classes, ").append(OK.get()).append(" ok, may-miss ")
         .append(MAY_MISS.size()).append(", skipped ").append(SKIPPED.size());
      if (unaudited > 0) {
         sb.append(", UNAUDITED ").append(unaudited);
      }
      int off = UNAUDITED_OFF.get();
      if (off > 0) {
         sb.append(", UNAUDITED (audit off) ").append(off);
      }
      if (errors > 0) {
         sb.append(", AUDIT ERRORS ").append(errors);
      }
      sb.append(String.format(Locale.ROOT, " | %.1f ms", AUDIT_NS.get() / 1e6));
      if (missed > 0 && !"on".equals(s)) {
         sb.append(" | audit ").append(s);
      }
      out.add(sb.toString());
      for (String m : MISSED) {
         out.add("  MISSED " + m);
      }
      return out;
   }

   // /aeterna prof summary section "mixinAudit"
   public static String json() {
      StringBuilder sb = new StringBuilder(2048);
      sb.append("{\"state\": ");
      quote(sb, state);
      sb.append(", \"injectorKinds\": ").append(injectorKinds).append(", \"classes\": ").append(CLASSES.get()).append(", \"pairs\": ")
         .append(PAIRS.get()).append(", \"unauditedOff\": ").append(UNAUDITED_OFF.get()).append(", \"handlers\": ").append(HANDLERS.get()).append(", \"ok\": ").append(OK.get()).append(", \"calls\": ")
         .append(CALLS.get()).append(String.format(Locale.ROOT, ", \"auditMs\": %.3f, \"maxClassMs\": %.3f", AUDIT_NS.get() / 1e6, maxClassNs / 1e6))
         .append(", \"maxClass\": ");
      quote(sb, maxClass);
      sb.append(", \"missed\": ");
      list(sb, MISSED);
      sb.append(", \"mayMiss\": ");
      list(sb, MAY_MISS);
      sb.append(", \"skipped\": ");
      list(sb, SKIPPED);
      ArrayList<String> unaudited = new ArrayList<>();
      for (Pending p : PENDING.values()) {
         unaudited.add(p.target + " " + p.mixins);
      }
      sb.append(", \"unaudited\": ");
      list(sb, unaudited);
      sb.append(", \"errors\": ");
      list(sb, ERRORS);
      return sb.append('}').toString();
   }

   public static void logSummary(String when) {
      int missed = MISSED.size();
      String line = String.format(Locale.ROOT, "when=%s state=%s injectorKinds=%d classes=%d pairs=%d handlers=%d ok=%d calls=%d missed=%d mayMiss=%d "
            + "skipped=%d unaudited=%d unauditedOff=%d errors=%d auditMs=%.3f maxClassMs=%.3f maxClass=%s", when, state, injectorKinds, CLASSES.get(), PAIRS.get(),
         HANDLERS.get(), OK.get(), CALLS.get(), missed, MAY_MISS.size(), SKIPPED.size(), PENDING.size(), UNAUDITED_OFF.get(), ERRORS.size(), AUDIT_NS.get() / 1e6,
         maxClassNs / 1e6, maxClass);
      if (missed > 0 || !"on".equals(state) || !ERRORS.isEmpty()) {
         LOG.error("[MIXIN][SUMMARY] {}", line);
         LOG.error("[MIXIN][SUMMARY-MISSED] {}", MISSED);
      } else {
         LOG.info("[MIXIN][SUMMARY] {}", line);
      }
   }

   private static void list(StringBuilder sb, List<String> items) {
      sb.append('[');
      for (int i = 0; i < items.size(); i++) {
         if (i > 0) {
            sb.append(", ");
         }
         quote(sb, items.get(i));
      }
      sb.append(']');
   }

   private static void quote(StringBuilder sb, @Nullable String s) {
      sb.append('"');
      if (s != null) {
         for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            if (c == '"' || c == '\\') {
               sb.append('\\').append(c);
            } else if (c < 0x20) {
               sb.append(String.format(Locale.ROOT, "\\u%04x", (int) c));
            } else {
               sb.append(c);
            }
         }
      }
      sb.append('"');
   }
}
