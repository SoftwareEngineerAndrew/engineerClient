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
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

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
   private @Nullable List<Texture> aeterna$cachedTextureList;

   @Unique
   private Texture @Nullable [] aeterna$cachedTextures;

   @Unique
   private long aeterna$resolvedFrame = -1L;

   // P39: vanilla prepare's model-view copy (26.3 javap @59, its only use: writeDynamicTransforms' argument, which DynamicGpuData
   // keeps by reference until DynamicGpuData.reset; Polydium's outline scissor keeps it on the PreparedRenderType for the same
   // frame's outline pass) from the frame pool instead of a new Matrix4f per prepare (2.75 MB/s in 151716). Same reasoning and
   // automatic fallback as aeterna$writeDynamicTransforms below; getModelViewMatrixCopy = assertOnRenderThread + new Matrix4f(stack).
   @Redirect(method = "prepare", at = @At(value = "INVOKE", target = "Lcom/mojang/blaze3d/systems/RenderSystem;getModelViewMatrixCopy()Lorg/joml/Matrix4f;"))
   private Matrix4f aeterna$pooledModelView() {
      RenderSystem.assertOnRenderThread();
      return io.github.aeterna.gpu.FrameMatrixPool.copy(RenderSystem.getModelViewStack());
   }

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
   public java.util.function.@Nullable Consumer<Matrix4f> aeterna$layeringModifier() {
      return ((RenderSetupAccessor)(Object)this.state).aeterna$layeringTransform().getModifier();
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
      // must copy (DynamicGpuDataStorageMapped keeps the Matrix4f ref in lastData until DynamicGpuData.reset): a frame-pooled copy
      return this.writeDynamicTransforms(io.github.aeterna.gpu.FrameMatrixPool.copy(modelView));
   }

   @Override
   public void aeterna$resolveTextures(long frame) {
      if (frame == this.aeterna$resolvedFrame) {
         return;
      }
      Minecraft mc = Minecraft.getInstance();
      List<Texture> list = this.state.prepareTextures(
         mc.getTextureManager(),
         RenderSystem.getSamplerCache(),
         mc.gameRenderer.overlayTexture().getTextureView(),
         mc.gameRenderer.lightmap()
      );
      Texture[] textures = this.aeterna$cachedTextures;
      if (textures == null || list != this.aeterna$cachedTextureList) {
         textures = list.toArray(Texture[]::new);
         this.aeterna$cachedTextures = textures;
         this.aeterna$cachedTextureList = list;
      }
      this.aeterna$resolvedFrame = frame;
   }

   @Override
   public boolean aeterna$bindTextures(RenderPass pass, long frame) {
      Texture[] textures = this.aeterna$cachedTextures;
      if (frame != this.aeterna$resolvedFrame || textures == null) {
         return false;
      }
      for (int i = 0; i < textures.length; i++) {
         Texture tex = textures[i];
         pass.setUniform(tex.name(), tex.textureView(), tex.sampler());
      }
      return true;
   }

   @Override
   public boolean aeterna$bindTextures(RenderPass pass, long frame, io.github.aeterna.gpu.GpuPassState passState) {
      Texture[] textures = this.aeterna$cachedTextures;
      if (frame != this.aeterna$resolvedFrame || textures == null) {
         return false;
      }
      for (int i = 0; i < textures.length; i++) {
         Texture tex = textures[i];
         passState.bindSampler(pass, tex.name(), tex.textureView(), tex.sampler());
      }
      return true;
   }
}
