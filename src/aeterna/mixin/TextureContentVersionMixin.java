package io.github.aeterna.mixin;

import com.mojang.renderpearl.api.commands.RenderPassDescriptor;
import com.mojang.renderpearl.api.textures.GpuTexture;
import com.mojang.renderpearl.api.textures.GpuTextureView;
import com.mojang.renderpearl.frontend.FrontendCommandEncoder;
import io.github.aeterna.gui.GpuTextureContentVersion;
import io.github.aeterna.gui.GuiContentHasher;
import java.util.List;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

// Every texture write path of the frontend encoder bumps the written texture's content version (zero-alloc
// @ModifyVariable pass-throughs). Retained HUD content hashes mix the version of every texture a captured element samples.
@Mixin(FrontendCommandEncoder.class)
abstract class TextureContentVersionMixin {
   @Unique
   private static void aeterna$bump(GpuTexture texture) {
      if (GuiContentHasher.tracking && texture instanceof GpuTextureContentVersion v) {
         v.aeterna$bumpContentVersion();
         GuiContentHasher.textureWrites++;
      }
   }

   @ModifyVariable(
      method = "createRenderPass(Lcom/mojang/renderpearl/api/commands/RenderPassDescriptor;)Lcom/mojang/renderpearl/api/commands/RenderPass;",
      at = @At("HEAD"),
      argsOnly = true
   )
   private RenderPassDescriptor aeterna$versionPassTargets(RenderPassDescriptor descriptor) {
      if (descriptor != null && GuiContentHasher.tracking) {
         List<RenderPassDescriptor.Attachment<java.util.Optional<org.joml.Vector4fc>>> colors = descriptor.colorAttachments();
         if (colors != null) {
            for (int i = 0, n = colors.size(); i < n; i++) {
               RenderPassDescriptor.Attachment<?> a = colors.get(i);
               GpuTextureView view = a != null ? a.textureView() : null;
               if (view != null) {
                  aeterna$bump(view.texture());
               }
            }
         }
         RenderPassDescriptor.Attachment<?> depth = descriptor.depthAttachment();
         if (depth != null && depth.textureView() != null) {
            aeterna$bump(depth.textureView().texture());
         }
      }
      return descriptor;
   }

   @ModifyVariable(method = "clearColorTexture", at = @At("HEAD"), argsOnly = true)
   private GpuTexture aeterna$versionClear(GpuTexture texture) {
      aeterna$bump(texture);
      return texture;
   }

   @ModifyVariable(
      method = {
         "clearColorAndDepthTextures(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/renderpearl/api/textures/GpuTexture;D)V",
         "clearColorAndDepthTextures(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lorg/joml/Vector4fc;Lcom/mojang/renderpearl/api/textures/GpuTexture;DIIIII)V"
      },
      at = @At("HEAD"),
      argsOnly = true,
      ordinal = 0
   )
   private GpuTexture aeterna$versionClearColorAndDepth(GpuTexture color) {
      aeterna$bump(color);
      return color;
   }

   @ModifyVariable(
      method = {
         "writeToTexture(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;)V",
         "writeToTexture(Lcom/mojang/renderpearl/api/textures/GpuTexture;Lcom/mojang/blaze3d/platform/NativeImage;IIII)V",
         "writeToTexture(Lcom/mojang/renderpearl/api/textures/GpuTexture;Ljava/nio/ByteBuffer;IIIIII)V",
         "copyBufferToTexture"
      },
      at = @At("HEAD"),
      argsOnly = true
   )
   private GpuTexture aeterna$versionWrite(GpuTexture texture) {
      aeterna$bump(texture);
      return texture;
   }

   @ModifyVariable(method = "copyTextureToTexture", at = @At("HEAD"), argsOnly = true, ordinal = 1)
   private GpuTexture aeterna$versionCopyDst(GpuTexture dst) {
      aeterna$bump(dst);
      return dst;
   }
}
