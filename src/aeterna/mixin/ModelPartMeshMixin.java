package io.github.aeterna.mixin;

import io.github.aeterna.gpu.ModelPartAccess;
import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

// Project J: per-part state for RetainedModelEngine (retained meshes, children snapshot). Fields only, no injection.
@Mixin(ModelPart.class)
abstract class ModelPartMeshMixin implements ModelPartAccess {
   @Shadow
   @Final
   private List<ModelPart.Cube> cubes;

   @Shadow
   @Final
   private Map<String, ModelPart> children;

   @Unique
   private ModelPart @Nullable [] aeterna$childArray;

   @Unique
   private @Nullable Object aeterna$partMeshes;

   @Override
   public List<ModelPart.Cube> aeterna$cubes() {
      return this.cubes;
   }

   @Override
   public Map<String, ModelPart> aeterna$children() {
      return this.children;
   }

   @Override
   public ModelPart @Nullable [] aeterna$childArray() {
      return this.aeterna$childArray;
   }

   @Override
   public void aeterna$setChildArray(ModelPart @Nullable [] children) {
      this.aeterna$childArray = children;
   }

   @Override
   public @Nullable Object aeterna$partMeshes() {
      return this.aeterna$partMeshes;
   }

   @Override
   public void aeterna$setPartMeshes(@Nullable Object meshes) {
      this.aeterna$partMeshes = meshes;
   }
}
