package io.github.aeterna.mixin;
import com.mojang.blaze3d.systems.RenderSystem; import com.mojang.renderpearl.api.buffers.GpuBufferSlice; import com.mojang.renderpearl.api.commands.RenderPass; import com.mojang.renderpearl.api.pipeline.RenderPipeline; import io.github.aeterna.FastHashHolder; import io.github.aeterna.gpu.*; import java.util.List; import net.minecraft.client.Minecraft; import net.minecraft.client.renderer.oit.*; import net.minecraft.client.renderer.rendertype.*; import net.minecraft.client.renderer.rendertype.PreparedRenderType.Texture; import org.joml.Matrix4f; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*;

@Mixin(RenderType.class)
abstract class RenderTypePrepareMixin implements RenderTypePrepareAccess, FastHashHolder {
   @Shadow @Final protected String name;
   @Shadow @Final private RenderSetup state;
   @Shadow protected abstract GpuBufferSlice writeDynamicTransforms(Matrix4f modelView);
   @Unique private int aeterna$idHash;
   @Unique private long aeterna$resolvedFrame = -1L;
   @Unique private @Nullable List<Texture> aeterna$cachedTextureList;
   @Unique private Texture @Nullable [] aeterna$cachedTextures;

   @Override public int aeterna$idHash() { int h = this.aeterna$idHash; if (h == 0) { h = System.identityHashCode(this); if (h == 0) h = 1; this.aeterna$idHash = h; } return h; }
   @Override public String aeterna$name() { return this.name; }
   @Override public boolean aeterna$hasOit() { return ((RenderSetupAccessor)(Object)this.state).aeterna$oitPipelineSet() != null; }
   @Override public boolean aeterna$usesDefaultDynamicTransform() {
      RenderSetupAccessor acc = (RenderSetupAccessor)(Object)this.state;
      return acc.aeterna$layeringTransform() == LayeringTransform.NO_LAYERING && acc.aeterna$textureTransform() == TextureTransform.DEFAULT_TEXTURING;
   }
   @Override public @Nullable RenderPipeline aeterna$resolvePipeline(@Nullable OitStage s) {
      if (s == null) return ((RenderType)(Object)this).pipeline();
      OitPipelineSet set = ((RenderSetupAccessor)(Object)this.state).aeterna$oitPipelineSet();
      return set == null ? null : set.getPipeline(s);
   }
   @Override public GpuBufferSlice aeterna$writeDynamicTransforms(Matrix4f mv) { return this.writeDynamicTransforms(new Matrix4f(mv)); }

   @Override public void aeterna$resolveTextures(long frame) {
      if (frame == this.aeterna$resolvedFrame) return;
      Minecraft mc = Minecraft.getInstance();
      List<Texture> list = this.state.prepareTextures(mc.getTextureManager(), RenderSystem.getSamplerCache(), mc.gameRenderer.overlayTexture().getTextureView(), mc.gameRenderer.lightmap());
      Texture[] textures = this.aeterna$cachedTextures;
      if (textures == null || list != this.aeterna$cachedTextureList) {
         textures = list.toArray(Texture[]::new);
         this.aeterna$cachedTextures = textures;
         this.aeterna$cachedTextureList = list;
      }
      this.aeterna$resolvedFrame = frame;
   }

   @Override public boolean aeterna$bindTextures(RenderPass pass, long frame) {
      Texture[] textures = this.aeterna$cachedTextures;
      if (frame != this.aeterna$resolvedFrame || textures == null) return false;
      for (Texture tex : textures) pass.setUniform(tex.name(), tex.textureView(), tex.sampler());
      return true;
   }

   @Override public boolean aeterna$bindTextures(RenderPass pass, long frame, io.github.aeterna.gpu.GpuPassState passState) {
      Texture[] textures = this.aeterna$cachedTextures;
      if (frame != this.aeterna$resolvedFrame || textures == null) return false;
      for (Texture tex : textures) passState.bindSampler(pass, tex.name(), tex.textureView(), tex.sampler());
      return true;
   }
}
