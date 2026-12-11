package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.InsnNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;

// The injection audit (MixinGate) on synthetic final classes: what counts as an injection site, which merged method belongs to which
// handler, and the need rule (require / expect). The real Mixin path (export hook, registry) is checked in game by [MIXIN][SUMMARY].
class MixinGateTest {
   private static final String INJECT = "Lorg/spongepowered/asm/mixin/injection/Inject;";
   private static final String WRAP = "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;";
   private static final Set<String> KINDS = Set.of(INJECT, WRAP);
   private static final String M = "com.example.mixin.FooMixin";
   private static final String N = "com.example.mixin.OtherMixin";

   private static MethodNode handler(String name, String kind, Object... values) {
      MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE, name, "()V", null, null);
      AnnotationNode a = new AnnotationNode(kind);
      for (int i = 0; i < values.length; i += 2) {
         a.visit((String) values[i], values[i + 1]);
      }
      m.visibleAnnotations = new ArrayList<>(List.of(a));
      return m;
   }

   private static MethodNode merged(String name, String mixin) {
      MethodNode m = new MethodNode(Opcodes.ACC_PRIVATE, name, "()V", null, null);
      AnnotationNode a = new AnnotationNode(MixinGate.MERGED);
      a.visit("mixin", mixin);
      a.visit("priority", 1000);
      m.visibleAnnotations = new ArrayList<>(List.of(a));
      m.instructions.add(new InsnNode(Opcodes.RETURN));
      return m;
   }

   private static MethodInsnNode call(String owner, String name) {
      return new MethodInsnNode(Opcodes.INVOKESPECIAL, owner, name, "()V");
   }

   @Test
   void needIsRequireOrExpectAndExpectZeroIsTheOnlyAllowance() {
      assertEquals(1, MixinGate.need(-1, -1), "unset: Mixin's expect default 1");
      assertEquals(1, MixinGate.need(0, -1), "require = 0 alone still must apply");
      assertEquals(0, MixinGate.need(0, 0), "require = 0, expect = 0: may miss");
      assertEquals(0, MixinGate.need(-1, 0));
      assertEquals(2, MixinGate.need(2, -1));
      assertEquals(3, MixinGate.need(3, 1));
   }

   @Test
   void handlersComeFromInjectorAnnotationsOnly() {
      ClassNode mixin = new ClassNode();
      mixin.methods.add(handler("ec$hit", INJECT));
      mixin.methods.add(handler("ec$optional", INJECT, "require", 0, "expect", 0));
      mixin.methods.add(handler("ec$wrap", WRAP, "require", 2));
      mixin.methods.add(new MethodNode(Opcodes.ACC_PUBLIC, "ec$helper", "()V", null, null));
      MethodNode shadow = handler("ec$notInjector", "Lorg/spongepowered/asm/mixin/Shadow;");
      mixin.methods.add(shadow);
      MixinGate.Handler[] hs = MixinGate.handlers(mixin, KINDS);
      assertEquals(3, hs.length);
      assertEquals("ec$hit", hs[0].name);
      assertEquals("Inject", hs[0].kind);
      assertEquals(1, hs[0].need);
      assertEquals(0, hs[1].need);
      assertEquals("WrapOperation", hs[2].kind);
      assertEquals(2, hs[2].need);
   }

   @Test
   void mergedNamesMapToTheLongestHandlerAndSugarBridgesToTheirHandler() {
      MixinGate.Handler[] hs = {new MixinGate.Handler("foo", "Inject", 1, ""), new MixinGate.Handler("ec$foo", "Inject", 1, "")};
      assertEquals(1, MixinGate.handlerOf(hs, "handler$zza000$engineerclient$ec$foo"));
      assertEquals(0, MixinGate.handlerOf(hs, "handler$zza000$engineerclient$foo"));
      assertEquals(1, MixinGate.handlerOf(hs, "ec$foo"), "unrenamed");
      assertEquals(1, MixinGate.handlerOf(hs, "handler$zza000$engineerclient$ec$foo$mixinextras$bridge"));
      assertEquals(1, MixinGate.handlerOf(hs, "handler$zza000$engineerclient$ec$foo$mixinextras$bridge$1"));
      assertEquals(-1, MixinGate.handlerOf(hs, "handler$zza000$engineerclient$xfoo"), "suffix must start after a '$'");
      assertEquals(-1, MixinGate.handlerOf(hs, "handler$zza000$engineerclient$ec$foo2"));
   }

   @Test
   void onlyCallsFromOutsideTheMixinCountAsInjections() {
      String t = "net/example/Target";
      ClassNode target = new ClassNode();
      target.name = t;
      MethodNode run = new MethodNode(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
      target.methods.add(run);
      // injected call, applied after the mixin's postApply by a late injector: only the final class shows it
      run.instructions.add(call(t, "handler$zza000$mod$ec$hit"));
      // sugar: the site calls the bridge, the bridge (merged from the same mixin) calls the handler
      run.instructions.add(call(t, "handler$zzb000$mod$ec$sugar$mixinextras$bridge"));
      // same name on another owner: not this class's handler
      run.instructions.add(call("net/example/Elsewhere", "handler$zzc000$mod$ec$miss"));
      // another mixin's handler with the same original name
      run.instructions.add(call(t, "handler$zzd000$mod$ec$miss"));
      run.instructions.add(new InsnNode(Opcodes.RETURN));
      target.methods.add(merged("handler$zza000$mod$ec$hit", M));
      MethodNode bridge = merged("handler$zzb000$mod$ec$sugar$mixinextras$bridge", M);
      bridge.instructions.insert(call(t, "handler$zzb000$mod$ec$sugar"));
      target.methods.add(bridge);
      target.methods.add(merged("handler$zzb000$mod$ec$sugar", M));
      MethodNode missHandler = merged("handler$zzc000$mod$ec$miss", M);
      // a handler calling another handler of its own mixin is not an injection site
      missHandler.instructions.insert(call(t, "handler$zze000$mod$ec$optional"));
      target.methods.add(missHandler);
      target.methods.add(merged("handler$zze000$mod$ec$optional", M));
      target.methods.add(merged("handler$zzd000$mod$ec$miss", N));

      MixinGate.Handler[][] hs = {
         {new MixinGate.Handler("ec$hit", "ModifyExpressionValue", 1, ""), new MixinGate.Handler("ec$sugar", "Inject", 1, ""),
            new MixinGate.Handler("ec$miss", "Inject", 1, ""), new MixinGate.Handler("ec$optional", "Inject", 0, "")},
         {new MixinGate.Handler("ec$miss", "Inject", 1, "")}};
      MixinGate.Verdict[][] v = MixinGate.audit(target, new String[]{M, N}, hs);

      assertEquals(1, v[0][0].calls);
      assertFalse(v[0][0].missed());
      assertEquals(1, v[0][1].calls, "bridge counted once, bridge -> handler not counted");
      assertEquals(2, v[0][1].merged, "handler + bridge");
      assertEquals(0, v[0][2].calls);
      assertTrue(v[0][2].missed());
      assertEquals(0, v[0][3].calls);
      assertFalse(v[0][3].missed());
      assertTrue(v[0][3].mayMissHit());
      assertEquals(1, v[1][0].calls, "the other mixin's ec$miss is applied");
      assertFalse(v[1][0].missed());
   }

   @Test
   void needAboveOneNeedsThatManySites() {
      String t = "net/example/Target";
      ClassNode target = new ClassNode();
      target.name = t;
      MethodNode run = new MethodNode(Opcodes.ACC_PUBLIC, "run", "()V", null, null);
      run.instructions.add(call(t, "redirect$zza000$mod$ec$two"));
      run.instructions.add(new InsnNode(Opcodes.RETURN));
      target.methods.add(run);
      target.methods.add(merged("redirect$zza000$mod$ec$two", M));
      MixinGate.Verdict[][] v = MixinGate.audit(target, new String[]{M}, new MixinGate.Handler[][]{{new MixinGate.Handler("ec$two", "Redirect", 2, "")}});
      assertEquals(1, v[0][0].calls);
      assertTrue(v[0][0].missed(), "require = 2 with one site");
   }

   @Test
   void jsonAndOverlayLinesStayWellFormedBeforeAnyAudit() {
      String json = MixinGate.json();
      assertTrue(json.startsWith("{\"state\": ") && json.endsWith("}"));
      assertTrue(json.contains("\"missed\": ["));
      assertFalse(MixinGate.describeLines().isEmpty());
   }

   // no extension registered (the case here: no Mixin transformer in the test JVM): an applied pair is counted as unaudited and the
   // ClassNode is not held, and the HUD line says the audit is not on instead of reporting early (pre-late-injector) misses
   @Test
   void appliedWithoutTheExtensionIsCountedNotRetained() {
      org.objectweb.asm.tree.ClassNode node = new org.objectweb.asm.tree.ClassNode();
      node.name = "t/NotAudited";
      MixinGate.applied("t.NotAudited", node, "m.Mixin");
      MixinGate.exported(node);
      String head = MixinGate.describeLines().get(0);
      assertTrue(head.startsWith("MIXIN AUDIT "), head);
      assertTrue(head.contains("UNAUDITED (audit off) "), head);
      assertTrue(MixinGate.json().contains("\"unauditedOff\": "));
   }
}
