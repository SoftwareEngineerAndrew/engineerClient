package io.github.aeterna;

// Plugin of the configs whose mixins may be absent (defaultRequire 0): the Sodium config applies only inside MixinGate.SODIUM_RANGE.
// Every applied handler is audited like every other config's (MixinAuditPlugin -> MixinGate).
public final class OptionalMixinPlugin extends MixinAuditPlugin {
   @Override
   public boolean shouldApplyMixin(String targetClassName, String mixinClassName) {
      if (this.mixinPackage.endsWith(".sodium") && !MixinGate.sodiumOk()) {
         boolean present = MixinGate.hasSodium();
         MixinGate.skipped(mixinClassName, targetClassName, present ? "Sodium outside " + MixinGate.SODIUM_RANGE : "Sodium absent", present);
         return false;
      }
      return true;
   }
}
