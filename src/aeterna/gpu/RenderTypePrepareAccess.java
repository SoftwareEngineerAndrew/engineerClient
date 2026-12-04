package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.oit.OitStage;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

/**
 * Bridge into {@link net.minecraft.client.renderer.rendertype.RenderType} for binding retained GPU
 * draws directly on a {@link RenderPass} without allocating transient {@code PreparedRenderType} objects.
 */
public interface RenderTypePrepareAccess {
   String aeterna$name();

   boolean aeterna$hasOit();

   boolean aeterna$usesDefaultDynamicTransform();

   @Nullable RenderPipeline aeterna$resolvePipeline(@Nullable OitStage oitStage);

   GpuBufferSlice aeterna$writeDynamicTransforms(Matrix4f modelView);

   void aeterna$bindTextures(RenderPass pass);
}
