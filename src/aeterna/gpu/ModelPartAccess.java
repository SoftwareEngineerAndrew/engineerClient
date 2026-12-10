package io.github.aeterna.gpu;

import java.util.List;
import java.util.Map;
import net.minecraft.client.model.geom.ModelPart;
import org.jspecify.annotations.Nullable;

/** Duck interface on {@link ModelPart} (ModelPartMeshMixin): the part's cubes / children and RetainedModelEngine's per-part state. */
public interface ModelPartAccess {
   List<ModelPart.Cube> aeterna$cubes();

   Map<String, ModelPart> aeterna$children();

   /** Children in vanilla's iteration order (children.values()), snapshotted; null until first traversal. */
   ModelPart @Nullable [] aeterna$childArray();

   void aeterna$setChildArray(ModelPart @Nullable [] children);

   /** RetainedModelEngine.PartMeshes (one retained mesh per vertex format), null until first use. */
   @Nullable Object aeterna$partMeshes();

   void aeterna$setPartMeshes(@Nullable Object meshes);

   /** RetainedModelEngine.ModelSet of every model whose root is this part, null until first use. */
   @Nullable Object aeterna$modelSet();

   void aeterna$setModelSet(@Nullable Object set);
}
