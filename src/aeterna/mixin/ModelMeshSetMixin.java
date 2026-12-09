package io.github.aeterna.mixin;

import io.github.aeterna.gpu.ModelMeshSetHolder;
import net.minecraft.client.model.Model;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;

// Project J: RetainedModelEngine's per-model validation record (one field, no injection).
@Mixin(Model.class)
abstract class ModelMeshSetMixin implements ModelMeshSetHolder {
   @Unique
   private @Nullable Object aeterna$meshSet;

   @Override
   public @Nullable Object aeterna$meshSet() {
      return this.aeterna$meshSet;
   }

   @Override
   public void aeterna$setMeshSet(@Nullable Object set) {
      this.aeterna$meshSet = set;
   }
}
