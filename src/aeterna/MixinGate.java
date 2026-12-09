package io.github.aeterna;

import java.util.ArrayList;
import java.util.List;
import net.fabricmc.loader.api.FabricLoader;
import net.fabricmc.loader.api.ModContainer;
import net.fabricmc.loader.api.metadata.version.VersionPredicate;
import org.objectweb.asm.tree.AbstractInsnNode;
import org.objectweb.asm.tree.AnnotationNode;
import org.objectweb.asm.tree.ClassNode;
import org.objectweb.asm.tree.MethodInsnNode;
import org.objectweb.asm.tree.MethodNode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

// Mixin-time checks (no game classes): the Sodium range every Sodium mixin was checked against (0.9.3 and 0.9.4 are byte-identical
// for every target), and the applied/failed report for configs whose injectors are optional (defaultRequire 0).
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

   // Injector handlers of the mixin that no instruction of the target calls after application (their injection point matched
   // nothing). Merged handlers keep the original name as the suffix after the last '$'.
   public static List<String> unmatchedHandlers(ClassNode target, @org.jspecify.annotations.Nullable ClassNode mixinNode) {
      List<String> out = new ArrayList<>();
      if (mixinNode == null) {
         return out;
      }
      for (MethodNode m : mixinNode.methods) {
         if (!isInjector(m)) {
            continue;
         }
         if (!called(target, m.name)) {
            out.add(m.name);
         }
      }
      return out;
   }

   private static boolean isInjector(MethodNode m) {
      return hasInjector(m.visibleAnnotations) || hasInjector(m.invisibleAnnotations);
   }

   private static boolean hasInjector(List<AnnotationNode> list) {
      if (list == null) {
         return false;
      }
      for (AnnotationNode a : list) {
         if (a.desc.startsWith("Lorg/spongepowered/asm/mixin/injection/") && !a.desc.contains("/callback/")
            || a.desc.startsWith("Lcom/llamalad7/mixinextras/injector/")) {
            return true;
         }
      }
      return false;
   }

   private static boolean called(ClassNode target, String handler) {
      String suffix = "$" + handler;
      for (MethodNode tm : target.methods) {
         for (AbstractInsnNode insn : tm.instructions) {
            if (insn instanceof MethodInsnNode call && call.owner.equals(target.name)
               && (call.name.equals(handler) || call.name.endsWith(suffix))) {
               return true;
            }
         }
      }
      return false;
   }

   public static void report(String targetClassName, IMixinInfo mixin, ClassNode target) {
      List<String> missing = unmatchedHandlers(target, mixin.getClassNode(0));
      if (missing.isEmpty()) {
         LOG.info("[MIXIN][APPLIED] {} -> {}", mixin.getName(), targetClassName);
      } else {
         LOG.warn("[MIXIN][PARTIAL] {} -> {}: no injection point for {}", mixin.getName(), targetClassName, missing);
      }
   }
}
