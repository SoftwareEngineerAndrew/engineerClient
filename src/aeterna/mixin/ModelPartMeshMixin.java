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
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Project J: per-part state for RetainedModelEngine (retained meshes, children snapshot, the validation record of models rooted
// here), and every constructed part queued for its meshes to be baked ahead of time. Parts are built when layer definitions are
// baked (resource reload); Model instances are not a bake trigger: vanilla wraps a part in a new Model.Simple on every
// submitModelPart call.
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

   @Unique
   private @Nullable Object aeterna$modelSet;

   @Inject(method = "<init>", at = @At("RETURN"))
   private void aeterna$queueBake(CallbackInfo ci) {
      io.github.aeterna.gpu.RetainedModelEngine.onPartConstructed((ModelPart)(Object)this);
   }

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

   @Override
   public @Nullable Object aeterna$modelSet() {
      return this.aeterna$modelSet;
   }

   @Override
   public void aeterna$setModelSet(@Nullable Object set) {
      this.aeterna$modelSet = set;
   }
}
