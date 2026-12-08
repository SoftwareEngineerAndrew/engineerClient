package io.github.aeterna.mixin;
import io.github.aeterna.ComponentVersionHolder; import it.unimi.dsi.fastutil.objects.Reference2ObjectMap; import net.minecraft.core.component.*; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(PatchedDataComponentMap.class)
abstract class PatchedDataComponentMapMixin implements ComponentVersionHolder {
   @Shadow private DataComponentMap prototype;
   @Shadow private Reference2ObjectMap<DataComponentType<?>, Object> patch;
   @Unique private int aeterna$version;

   @Inject(method = "ensureMapOwnership", at = @At("HEAD"))
   private void aeterna$bumpVersion(CallbackInfo ci) { this.aeterna$version++; }
   @Override public int aeterna$componentVersion() { return this.aeterna$version; }
   @Override public Reference2ObjectMap<DataComponentType<?>, Object> aeterna$patchMap() { return this.patch; }
   @Override public DataComponentMap aeterna$prototypeMap() { return this.prototype; }
}
