package io.github.aeterna;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.Type;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;

// Hooks that run per entity / per draw / per item every frame. A wrapped call (Operation.call) boxes its arguments into an Object[],
// a cancellable @Inject allocates its CallbackInfoReturnable, and MixinExtras turns any @Local on a @Redirect / @WrapOperation
// handler into a LocalRef allocated at the call site. None of those may come back on these paths (JFR: 6.3 + 1.7 + 0.5 MB/s).
class PerCallHookAllocTest {
   private static final String OPERATION = "Lcom/llamalad7/mixinextras/injector/wrapoperation/Operation;";
   private static final String CIR = "Lorg/spongepowered/asm/mixin/injection/callback/CallbackInfoReturnable;";
   private static final String LOCAL = "Lcom/llamalad7/mixinextras/sugar/Local;";
   private static final String REDIRECT = "Lorg/spongepowered/asm/mixin/injection/Redirect;";

   private static ClassNode read(String name) throws Exception {
      ClassNode c = new ClassNode();
      try (InputStream in = PerCallHookAllocTest.class.getClassLoader().getResourceAsStream(name.replace('.', '/') + ".class")) {
         new ClassReader(in.readAllBytes()).accept(c, ClassReader.SKIP_CODE);
      }
      return c;
   }

   private static List<String> allocatingHandlers(ClassNode c) {
      List<String> out = new ArrayList<>();
      for (MethodNode m : c.methods) {
         boolean redirectOrWrap = has(m.visibleAnnotations, REDIRECT) || has(m.invisibleAnnotations, REDIRECT)
            || has(m.visibleAnnotations, "Lcom/llamalad7/mixinextras/injector/wrapoperation/WrapOperation;");
         for (Type t : Type.getArgumentTypes(m.desc)) {
            if (t.getDescriptor().equals(OPERATION) || t.getDescriptor().equals(CIR)) {
               out.add(m.name + " takes " + t.getClassName());
            }
         }
         if (redirectOrWrap) {
            List<AnnotationNode>[][] params = new List[][]{m.visibleParameterAnnotations, m.invisibleParameterAnnotations};
            for (List<AnnotationNode>[] p : params) {
               if (p == null) {
                  continue;
               }
               for (List<AnnotationNode> a : p) {
                  if (has(a, LOCAL)) {
                     out.add(m.name + " has an @Local (becomes a LocalRef per call)");
                  }
               }
            }
         }
      }
      return out;
   }

   private static boolean has(List<AnnotationNode> list, String desc) {
      if (list == null) {
         return false;
      }
      for (AnnotationNode a : list) {
         if (a.desc.equals(desc)) {
            return true;
         }
      }
      return false;
   }

   private static MethodNode method(ClassNode c, String part) {
      return c.methods.stream().filter(m -> m.name.contains(part)).findFirst().orElseThrow(() -> new AssertionError(c.name + "." + part));
   }

   @Test
   void entitySubmitHookIsARedirect() throws Exception {
      ClassNode c = read("io.github.aeterna.mixin.EntityRenderDispatcherSubmitMixin");
      MethodNode m = method(c, "replaySubmit");
      assertTrue(has(m.visibleAnnotations, REDIRECT) || has(m.invisibleAnnotations, REDIRECT), "per-entity submit hook is a @Redirect");
      assertEquals(List.of(), allocatingHandlers(c));
   }

   @Test
   void drawMemoIsACallSiteRedirect() throws Exception {
      ClassNode c = read("io.github.aeterna.mixin.RenderTypeFeatureRendererGroupMixin");
      MethodNode m = method(c, "memoDraw");
      assertTrue(has(m.visibleAnnotations, REDIRECT) || has(m.invisibleAnnotations, REDIRECT));
      assertEquals(List.of(), allocatingHandlers(c));
      assertFalse(c.methods.stream().anyMatch(x -> x.name.contains("rememberDraw")), "hit and store live in one handler");
   }

   @Test
   void slotHeadScaleWrapsWithoutBoxing() throws Exception {
      assertEquals(List.of(), allocatingHandlers(read("com.engineerclient.mixin.SlotHeadScaleMixin")));
   }
}
