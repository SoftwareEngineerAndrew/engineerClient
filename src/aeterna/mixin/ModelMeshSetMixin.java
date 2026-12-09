package io.github.aeterna.mixin;

import io.github.aeterna.gpu.ModelMeshSetHolder;
import net.minecraft.client.model.Model;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Project J: RetainedModelEngine's per-model validation record, and every constructed model queued for its part meshes to be baked
// ahead of time (renderers build their models at resource reload, not when an entity is first seen).
@Mixin(Model.class)
abstract class ModelMeshSetMixin implements ModelMeshSetHolder {
   @Unique
   private @Nullable Object aeterna$meshSet;

   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$queueBake(CallbackInfo ci) {
      io.github.aeterna.gpu.RetainedModelEngine.onModelConstructed((Model<?>)(Object)this);
   }

   @Override
   public @Nullable Object aeterna$meshSet() {
      return this.aeterna$meshSet;
   }

   @Override
   public void aeterna$setMeshSet(@Nullable Object set) {
      this.aeterna$meshSet = set;
   }
}
