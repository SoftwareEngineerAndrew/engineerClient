package io.github.aeterna.mixin;

import io.github.aeterna.ComponentVersionHolder;
import it.unimi.dsi.fastutil.objects.Reference2ObjectMap;
import net.minecraft.core.component.DataComponentMap;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.PatchedDataComponentMap;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

/**
 * Tracks mutations on {@link PatchedDataComponentMap} via a monotonic version counter.
 * Verified against MC 26.3 bytecode: every mutator (set, remove, applyPatch, restorePatch,
 * clearPatch, setAll) invokes {@code ensureMapOwnership()} before modifying the patch map.
 */
@Mixin(PatchedDataComponentMap.class)
abstract class PatchedDataComponentMapMixin implements ComponentVersionHolder {
   @Shadow
   private DataComponentMap prototype;

   @Shadow
   private Reference2ObjectMap<DataComponentType<?>, Object> patch;

   @Unique
   private int aeterna$version;

   @Inject(method = "ensureMapOwnership", at = @At("HEAD"))
   private void aeterna$bumpVersion(CallbackInfo ci) {
      this.aeterna$version++;
   }

   @Override
   public int aeterna$componentVersion() {
      return this.aeterna$version;
   }

   @Override
   public Reference2ObjectMap<DataComponentType<?>, Object> aeterna$patchMap() {
      return this.patch;
   }

   @Override
   public DataComponentMap aeterna$prototypeMap() {
      return this.prototype;
   }
}
