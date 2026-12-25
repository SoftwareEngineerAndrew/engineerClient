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
// Decided once, from every mixin any config declares on a class of the chain OR A SUBCLASS of one (N20: renderers override
// shouldRender, entities override getBoundingBoxForCulling / affectedByCulling; the old scan looked only at the five base
// classes, so e.g. a mixin on LivingEntityRenderer was never seen). Declared mixins, not only applied ones: the answer does
// not depend on which renderer / entity classes happen to be loaded when the first entity is extracted.
public final class VisibleStampGate {
   private VisibleStampGate() {
   }

   static final String[] CHAIN_CLASSES = {
      "net/minecraft/client/renderer/extract/LevelExtractor", "net/minecraft/client/renderer/entity/EntityRenderDispatcher",
      "net/minecraft/client/renderer/entity/EntityRenderer", "net/minecraft/client/renderer/LevelRenderer", "net/minecraft/world/entity/Entity",
   };
   static final String[] CHAIN_METHODS = {"isEntityVisible", "shouldRender", "affectedByCulling", "getBoundingBoxForCulling", "isSectionCompiledAndVisible"};
   static final String[] REPLICATED = {"io.github.aeterna.", "com.engineerclient.", "adm.", "net.caffeinemc.mods.sodium."};
   // Polydium 1.4.32 rewrites with vanilla's answer (in-place inflate box, cached leash holder / head item); checked in bytecode
   static final java.util.Set<String> SAME_ANSWER = java.util.Set.of(
      "org.polyfrost.polydium.mixin.client.perf.MixinEntityCullBoxReuse",
      "org.polyfrost.polydium.mixin.client.perf.MixinLeashHolderLookup",
      "org.polyfrost.polydium.mixin.client.perf.MixinLivingRendererCullingHead"
   );

   private static int state;
   public static String foreign = "";
   public static int scannedTargets;
   public static int scannedMixins;
   // a config whose mixins could not be listed: its applied mixins were scanned instead (only loaded classes)
   public static int appliedFallbacks;

   public static boolean allowed() {
      if (state == 0) {
         state = scan() ? 1 : 2;
      }
      return state == 1;
   }

   private static boolean scan() {
      try {
         for (org.spongepowered.asm.mixin.transformer.Config config : org.spongepowered.asm.mixin.Mixins.getConfigs()) {
            org.spongepowered.asm.mixin.extensibility.IMixinConfig cfg = config.getConfig();
            for (String target : cfg.getTargets()) {
               String internal = target.replace('.', '/');
               if (!inChain(internal, VisibleStampGate::superOf)) {
                  continue;
               }
               scannedTargets++;
               for (IMixinInfo mixin : declaredMixins(cfg, target)) {
                  scannedMixins++;
                  if (replicated(mixin.getClassName())) {
                     continue;
                  }
                  if (touchesChain(mixin.getClassNode(0))) {
                     foreign = mixin.getClassName() + " -> " + internal;
                     if (io.github.aeterna.Tunables.devLogging) {
                        Aeterna.LOG.info("[VIS][STAMP_OFF] {} hooks the entity visibility chain: vanilla re-tests every entity", foreign);
                     }
                     return false;
                  }
               }
            }
         }
         if (io.github.aeterna.Tunables.devLogging) {
            Aeterna.LOG.info("[VIS][STAMP_ON] targets={} mixins={} appliedFallbacks={}", scannedTargets, scannedMixins, appliedFallbacks);
         }
         return true;
      } catch (Throwable t) {
         foreign = "scan failed: " + t;
         Aeterna.LOG.warn("[VIS][STAMP_OFF] {}", foreign);
         return false;
      }
   }

   // a chain class or a subclass of one (internal names); superOf gives a class's superclass or null
   static boolean inChain(String internal, java.util.function.Function<String, String> superOf) {
      String c = internal;
      for (int depth = 0; c != null && depth < 64; depth++) {
         for (String chain : CHAIN_CLASSES) {
            if (chain.equals(c)) {
               return true;
            }
         }
         if ("java/lang/Object".equals(c)) {
            return false;
         }
         c = superOf.apply(c);
      }
      return false;
   }

   private static String superOf(String internal) {
      ClassInfo info = ClassInfo.forName(internal);
      return info == null ? null : info.getSuperName();
   }

   // every mixin the config declares for this target (MixinConfig.getMixinsFor: public, on a package-private class);
   // the applied set (loaded classes only) if that is not reachable
   @SuppressWarnings("unchecked")
   private static Iterable<? extends IMixinInfo> declaredMixins(org.spongepowered.asm.mixin.extensibility.IMixinConfig cfg, String target) {
      try {
         java.lang.reflect.Method m = cfg.getClass().getMethod("getMixinsFor", String.class);
         m.setAccessible(true);
         return (java.util.List<? extends IMixinInfo>) m.invoke(cfg, target);
      } catch (Throwable t) {
         if (appliedFallbacks++ == 0) {
            Aeterna.LOG.warn("[VIS][STAMP_SCAN][FALLBACK] cannot list declared mixins ({}); scanning applied ones", t.toString());
         }
         ClassInfo info = ClassInfo.forName(target.replace('.', '/'));
         return info == null ? java.util.List.of() : info.getAppliedMixins();
      }
   }

   public static String line() {
      String st = state == 0 ? "undecided" : state == 1 ? "on" : "off (" + foreign + ")";
      return "stamp " + st + " targets " + scannedTargets + " mixins " + scannedMixins + (appliedFallbacks > 0 ? " FALLBACK " + appliedFallbacks : "");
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
