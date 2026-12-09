package io.github.aeterna;

import java.util.List;
import java.util.Set;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

// Plugin of the mixin configs whose injectors are optional (defaultRequire 0): logs every applied mixin and the handlers whose
// injection point matched nothing; the Sodium config applies only inside MixinGate.SODIUM_RANGE.
public final class OptionalMixinPlugin implements IMixinConfigPlugin {
   private boolean sodiumConfig;

   @Override
   public void onLoad(String mixinPackage) {
      this.sodiumConfig = mixinPackage.endsWith(".sodium");
   }

   @Override
   public String getRefMapperConfig() {
      return null;
   }

   @Override
   public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
      if (this.sodiumConfig && !MixinGate.sodiumOk()) {
         if (MixinGate.hasSodium()) {
            MixinGate.LOG.warn("[MIXIN][SKIPPED] {} (Sodium outside {})", mixinClassName, MixinGate.SODIUM_RANGE);
         }
         return false;
      }
      return true;
   }

   @Override
   public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
   }

   @Override
   public List<String> getMixins() {
      return null;
   }

   @Override
   public void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
   }

   @Override
   public void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
      MixinGate.report(targetClassName, mixinInfo, targetClass);
   }
}
