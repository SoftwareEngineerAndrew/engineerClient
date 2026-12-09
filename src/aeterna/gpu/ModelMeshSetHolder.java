package io.github.aeterna.gpu;

import org.jspecify.annotations.Nullable;

/** Duck interface on {@code net.minecraft.client.model.Model} (ModelMeshSetMixin): RetainedModelEngine's per-model validation record. */
public interface ModelMeshSetHolder {
   @Nullable Object aeterna$meshSet();

   void aeterna$setMeshSet(@Nullable Object set);
}
