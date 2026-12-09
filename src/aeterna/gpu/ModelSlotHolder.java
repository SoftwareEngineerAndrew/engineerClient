package io.github.aeterna.gpu;

import com.mojang.blaze3d.vertex.VertexSorting;
import org.jspecify.annotations.Nullable;

/**
 * Duck interface on {@code StagedVertexBuffer.Draw} (StagedDrawSlotMixin). A Draw is vanilla's draw slot for one render type in one
 * feature group; RetainedModelEngine attaches its instanced part records for that slot here, so they execute exactly where vanilla
 * executes the slot (same group, same phase, same position between the other render types' draws).
 */
public interface ModelSlotHolder {
   @Nullable Object aeterna$modelSlot();

   void aeterna$setModelSlot(@Nullable Object slot);

   /** Non-null = vanilla sorts this draw's quads on upload (classic transparency): instancing can't reproduce that order. */
   @Nullable VertexSorting aeterna$quadSorting();

   /** Vertices already appended to this draw (finished builders; the open builder's are on top of these). */
   int aeterna$vertexCount();
}
