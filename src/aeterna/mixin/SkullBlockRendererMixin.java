package io.github.aeterna.mixin;
import com.mojang.blaze3d.vertex.PoseStack; import io.github.aeterna.*; import io.github.aeterna.residency.*; import net.minecraft.client.renderer.SubmitNodeCollector; import net.minecraft.client.renderer.blockentity.SkullBlockRenderer; import net.minecraft.client.renderer.blockentity.state.SkullBlockRenderState; import net.minecraft.client.renderer.state.level.CameraRenderState; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(SkullBlockRenderer.class)
abstract class SkullBlockRendererMixin {
   @Unique private boolean aeterna$pushedHint;

   @Inject(method = "submit(Lnet/minecraft/client/renderer/blockentity/state/SkullBlockRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V", at = @At("HEAD"))
   private void aeterna$pushSkullHint(SkullBlockRenderState state, PoseStack ps, SubmitNodeCollector col, CameraRenderState cam, CallbackInfo ci) {
      this.aeterna$pushedHint = false;
      if (Aeterna.enabled && Aeterna.gpuRetained && state instanceof SkullRenderStateHolder holder) {
         SkullBlockResident r = holder.aeterna$skullResident();
         if (r != null && ModCompat.shouldRetainSkullBlock(r.skull)) {
            VertexReplay.pending = r.hint; VertexReplay.pendingSkull = r; this.aeterna$pushedHint = true;
         }
      }
   }

   @Inject(method = "submit(Lnet/minecraft/client/renderer/blockentity/state/SkullBlockRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;)V", at = @At("RETURN"))
   private void aeterna$popSkullHint(SkullBlockRenderState state, PoseStack ps, SubmitNodeCollector col, CameraRenderState cam, CallbackInfo ci) {
      if (this.aeterna$pushedHint) { VertexReplay.pending = null; VertexReplay.pendingSkull = null; this.aeterna$pushedHint = false; }
   }
}
