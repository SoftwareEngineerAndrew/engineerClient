package io.github.aeterna.mixin;

import com.mojang.blaze3d.systems.RenderSystem;
import com.mojang.renderpearl.api.buffers.GpuBufferSlice;
import com.mojang.renderpearl.api.commands.RenderPass;
import com.mojang.renderpearl.api.pipeline.RenderPipeline;
import io.github.aeterna.gpu.GpuRetainedPool;
import io.github.aeterna.gpu.RenderTypePrepareAccess;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.oit.OitPipelineSet;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.LayeringTransform;
import net.minecraft.client.renderer.rendertype.PreparedRenderType.Texture;
import net.minecraft.client.renderer.rendertype.RenderSetup;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.TextureTransform;
import org.joml.Matrix4f;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;

@Mixin(RenderType.class)
abstract class RenderTypePrepareMixin implements RenderTypePrepareAccess {
   @Shadow
   @Final
   protected String name;

   @Shadow
   @Final
   private RenderSetup state;

   @Shadow
   protected abstract GpuBufferSlice writeDynamicTransforms(Matrix4f modelView);

   @Unique
   private Texture @Nullable [] aeterna$cachedTextures;

   @Unique
   private int aeterna$cachedTexFrame = -1;

   @Override
   public String aeterna$name() {
      return this.name;
   }

   @Override
   public boolean aeterna$hasOit() {
      return ((RenderSetupAccessor)(Object)this.state).aeterna$oitPipelineSet() != null;
   }

   @Override
   public boolean aeterna$usesDefaultDynamicTransform() {
      RenderSetupAccessor accessor = (RenderSetupAccessor)(Object)this.state;
      return accessor.aeterna$layeringTransform() == LayeringTransform.NO_LAYERING
         && accessor.aeterna$textureTransform() == TextureTransform.DEFAULT_TEXTURING;
   }

   @Override
   public @Nullable RenderPipeline aeterna$resolvePipeline(@Nullable OitStage oitStage) {
      if (oitStage != null) {
         OitPipelineSet oitSet = ((RenderSetupAccessor)(Object)this.state).aeterna$oitPipelineSet();
         return oitSet == null ? null : oitSet.getPipeline(oitStage);
      }
      return ((RenderType)(Object)this).pipeline();
   }

   @Override
   public GpuBufferSlice aeterna$writeDynamicTransforms(Matrix4f modelView) {
      // Must copy: DynamicGpuDataStorageMapped retains the Matrix4f reference in lastData.
      return this.writeDynamicTransforms(new Matrix4f(modelView));
   }

   @Override
   public void aeterna$bindTextures(RenderPass pass) {
      int frame = GpuRetainedPool.textureBindFrame();
      Texture[] textures = this.aeterna$cachedTextures;
      if (textures == null || this.aeterna$cachedTexFrame != frame) {
         Minecraft mc = Minecraft.getInstance();
         List<Texture> list = this.state.prepareTextures(
            mc.getTextureManager(),
            RenderSystem.getSamplerCache(),
            mc.gameRenderer.overlayTexture().getTextureView(),
            mc.gameRenderer.lightmap()
         );
         textures = list.toArray(Texture[]::new);
         this.aeterna$cachedTextures = textures;
         this.aeterna$cachedTexFrame = frame;
      }
      for (int i = 0; i < textures.length; i++) {
         Texture tex = textures[i];
         pass.setUniform(tex.name(), tex.textureView(), tex.sampler());
      }
   }
}
