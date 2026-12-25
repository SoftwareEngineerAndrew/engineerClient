package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.pipeline.PrimitiveTopology;
import com.mojang.renderpearl.api.vertex.VertexFormat;
import net.minecraft.client.renderer.rendertype.RenderType;

public record RegionDrawSlice(
   GpuPassPhase phase,
   RenderType renderType,
   PrimitiveTopology topology,
   VertexFormat format,
   int vertexCount,
   byte[] localBytes
) {
}
