package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapmethod.WrapMethod; import com.llamalad7.mixinextras.injector.wrapoperation.Operation; import com.mojang.blaze3d.resource.GraphicsResourceAllocator; import com.mojang.blaze3d.vertex.PoseStack; import com.mojang.renderpearl.api.buffers.GpuBufferSlice; import io.github.aeterna.culling.SpatialVisibilityCache; import io.github.aeterna.gpu.GpuRegionBatchManager; import net.minecraft.client.renderer.*; import net.minecraft.client.renderer.state.level.*; import org.joml.Vector4f; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(LevelRenderer.class)
abstract class LevelRendererEntitiesMixin {
   @Shadow @Final private SubmitNodeStorage submitNodeStorage;

   @WrapMethod(method = "render")
   private void aeterna$scopeLevelPass(GraphicsResourceAllocator a, boolean ro, CameraRenderState c, GpuBufferSlice tf, Vector4f fc, boolean rs, boolean cb, Operation<Void> orig) {
      GpuRegionBatchManager.setActiveLevelStorage(this.submitNodeStorage);
      try { orig.call(a, ro, c, tf, fc, rs, cb); } finally { GpuRegionBatchManager.setActiveLevelStorage(null); }
   }

   @Inject(method = "submitEntities", at = @At("RETURN"))
   private void aeterna$submitRetainedDynamic(PoseStack ps, LevelRenderState rs, SubmitNodeCollector col, CallbackInfo ci) {
      SpatialVisibilityCache.submitRetainedDynamicParts(ps, rs.cameraRenderState, col);
   }
}
