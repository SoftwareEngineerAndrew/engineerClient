package io.github.aeterna;

import java.util.List;
import java.util.Set;
import org.jspecify.annotations.Nullable;
import org.objectweb.asm.tree.ClassNode;
import org.spongepowered.asm.mixin.extensibility.IMixinConfigPlugin;
import org.spongepowered.asm.mixin.extensibility.IMixinInfo;

// Plugin of every EngineerClient mixin config (MixinInjectionPointsTest fails a config without it): installs the injection audit
// (MixinGate) and hands it every applied mixin. Gating plugins extend it and override shouldApplyMixin only; the audit hooks are final.
public class MixinAuditPlugin implements IMixinConfigPlugin {
   protected String mixinPackage = "";

   @Override
   public final void onLoad(String mixinPackage) {
      this.mixinPackage = mixinPackage;
      MixinGate.install();
   }

   @Override
   public @Nullable String getRefMapperConfig() {
      return null;
   }

   @Override
   public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
      return true;
   }

   @Override
   public void acceptTargets(Set<String> myTargets, Set<String> otherTargets) {
   }

   @Override
   public @Nullable List<String> getMixins() {
      return null;
   }

   @Override
   public final void preApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
   }

   @Override
   public final void postApply(String targetClassName, ClassNode targetClass, String mixinClassName, IMixinInfo mixinInfo) {
      MixinGate.applied(targetClassName, targetClass, mixinClassName);
   }
}
