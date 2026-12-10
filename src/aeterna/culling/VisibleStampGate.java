package io.github.aeterna.culling;

import io.github.aeterna.Aeterna;
import java.util.List;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodNode;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;
import org.spongepowered.asm.mixin.transformer.ClassInfo;

// LevelExtractor's re-test of a prefilter survivor may be skipped only while EntityCullPredicate replicates everything
// isEntityVisible runs: no mixin other than EngineerClient's and Sodium's (both replicated) touches a method on its chain.
// Decided once, from the mixins Mixin applied to each class of the chain.
public final class VisibleStampGate {
   private VisibleStampGate() {
   }

   static final String[] CHAIN_CLASSES = {
      "net/minecraft/client/renderer/extract/LevelExtractor", "net/minecraft/client/renderer/entity/EntityRenderDispatcher",
      "net/minecraft/client/renderer/entity/EntityRenderer", "net/minecraft/client/renderer/LevelRenderer", "net/minecraft/world/entity/Entity",
   };
   static final String[] CHAIN_METHODS = {"isEntityVisible", "shouldRender", "affectedByCulling", "getBoundingBoxForCulling", "isSectionCompiledAndVisible"};
   static final String[] REPLICATED = {"io.github.aeterna.", "com.engineerclient.", "com.adm.", "net.caffeinemc.mods.sodium."};
   // Polydium 1.4.32 rewrites with vanilla's answer (in-place inflate box, cached leash holder / head item); checked in bytecode
   static final java.util.Set<String> SAME_ANSWER = java.util.Set.of(
      "org.polyfrost.polydium.mixin.client.perf.MixinEntityCullBoxReuse",
      "org.polyfrost.polydium.mixin.client.perf.MixinLeashHolderLookup",
      "org.polyfrost.polydium.mixin.client.perf.MixinLivingRendererCullingHead"
   );

   private static int state;
   public static String foreign = "";

   public static boolean allowed() {
      if (state == 0) {
         state = scan() ? 1 : 2;
      }
      return state == 1;
   }

   private static boolean scan() {
      try {
         for (String target : CHAIN_CLASSES) {
            ClassInfo info = ClassInfo.forName(target);
            if (info == null) {
               continue;
            }
            for (IMixinInfo mixin : info.getAppliedMixins()) {
               if (replicated(mixin.getClassName())) {
                  continue;
               }
               if (touchesChain(mixin.getClassNode(0))) {
                  foreign = mixin.getClassName() + " -> " + target;
                  Aeterna.LOG.info("[VIS][STAMP_OFF] {} hooks the entity visibility chain: vanilla re-tests every entity", foreign);
                  return false;
               }
            }
         }
         return true;
      } catch (Throwable t) {
         foreign = "scan failed: " + t;
         Aeterna.LOG.warn("[VIS][STAMP_OFF] {}", foreign);
         return false;
      }
   }

   static boolean replicated(String mixinClass) {
      if (SAME_ANSWER.contains(mixinClass)) {
         return true;
      }
      for (String p : REPLICATED) {
         if (mixinClass.startsWith(p)) {
            return true;
         }
      }
      return false;
   }

   // an injector whose method selector names a chain method, or a merged (overwritten / added) method of that name
   static boolean touchesChain(ClassNode mixin) {
      for (MethodNode m : mixin.methods) {
         if (chainName(m.name)) {
            return true;
         }
         if (annotated(m.visibleAnnotations) || annotated(m.invisibleAnnotations)) {
            return true;
         }
      }
      return false;
   }

   private static boolean annotated(List<AnnotationNode> annotations) {
      if (annotations == null) {
         return false;
      }
      for (AnnotationNode a : annotations) {
         if (a.values == null) {
            continue;
         }
         for (int i = 0; i + 1 < a.values.size(); i += 2) {
            if ("method".equals(a.values.get(i)) && a.values.get(i + 1) instanceof List<?> selectors) {
               for (Object s : selectors) {
                  if (s instanceof String sel && chainName(selectorName(sel))) {
                     return true;
                  }
               }
            }
         }
      }
      return false;
   }

   static String selectorName(String selector) {
      int end = selector.length();
      int paren = selector.indexOf('(');
      if (paren >= 0) {
         end = paren;
      }
      String s = selector.substring(0, end);
      int dot = s.lastIndexOf(';');
      return dot >= 0 ? s.substring(dot + 1) : s;
   }

   private static boolean chainName(String name) {
      for (String c : CHAIN_METHODS) {
         if (c.equals(name)) {
            return true;
         }
      }
      return false;
   }
}
