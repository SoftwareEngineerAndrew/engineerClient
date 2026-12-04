package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.rendertype.RenderType;

/**
 * Immutable region-local vertex payload for one retained draw slice.
 */
public record RegionDrawSlice(
   GpuPassPhase phase,
   RenderType renderType,
   PrimitiveTopology topology,
   VertexFormat format,
   int vertexCount,
   byte[] localBytes
) {
}
