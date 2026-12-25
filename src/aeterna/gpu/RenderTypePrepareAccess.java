package io.github.aeterna.gpu;

import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import net.minecraft.client.renderer.oit.OitStage;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;

// Binds retained GPU draws on a RenderPass without a transient PreparedRenderType each.
public interface RenderTypePrepareAccess {
   String aeterna$name();

   boolean aeterna$hasOit();

   boolean aeterna$usesDefaultDynamicTransform();

   // RenderSetup.layeringTransform's model-view modifier (null = NO_LAYERING); retained overlays apply the source type's own.
   java.util.function.@Nullable Consumer<Matrix4f> aeterna$layeringModifier();

   @Nullable RenderPipeline aeterna$resolvePipeline(@Nullable OitStage oitStage);

   GpuBufferSlice aeterna$writeDynamicTransforms(Matrix4f modelView);

   // prepare only: may load and upload textures
   void aeterna$resolveTextures(long frame);

   // false: not resolved this frame, nothing bound
   boolean aeterna$bindTextures(RenderPass pass, long frame);

   // per-slot deduplicated bind through GpuPassState -> skips Sampler1/2 and shared atlas rebinds across RenderTypes
   default boolean aeterna$bindTextures(RenderPass pass, long frame, GpuPassState passState) {
      return aeterna$bindTextures(pass, frame);
   }
}
