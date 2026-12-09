package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.blaze3d.vertex.PoseStack;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import io.github.aeterna.FreshStateMark;
import io.github.aeterna.SubmitReplay;
import io.github.aeterna.culling.NameTagVisibility;
import org.objectweb.asm.Opcodes;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyVariable;

@Mixin(EntityRenderer.class)
abstract class EntityRendererNameDisplayMixin {
   private static final String SUBMIT_NAME_DISPLAY =
      "submitNameDisplay(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;Lnet/minecraft/client/renderer/state/level/CameraRenderState;I)V";

   // Hide name tag mode: both isDiscrete reads (seeThrough = !isDiscrete, name and score lines) get the depth-tested value.
   @ModifyExpressionValue(
      method = SUBMIT_NAME_DISPLAY,
      at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;isDiscrete:Z", opcode = Opcodes.GETFIELD)
   )
   private boolean aeterna$hideModeDiscrete(boolean discrete, @Local(argsOnly = true) EntityRenderState state) {
      return NameTagVisibility.submitDiscrete(state, discrete);
   }

   @ModifyVariable(
      method = SUBMIT_NAME_DISPLAY,
      at = @At("HEAD"),
      ordinal = 0,
      argsOnly = true
   )
   private SubmitNodeCollector aeterna$liveNames(SubmitNodeCollector collector, @Local(argsOnly = true) PoseStack poseStack) {
      return SubmitReplay.redirectNameDisplay(collector, poseStack);
   }

   // = the end of finalizeRenderState (its only caller in 26.3, and nothing overrides it): no CallbackInfo per entity per frame.
   // RenderStateCache.refreshLive calls finalizeRenderState directly and marks there.
   @ModifyReturnValue(
      method = "createRenderState(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
      at = @At("RETURN")
   )
   private EntityRenderState aeterna$markFreshState(EntityRenderState state, @Local(argsOnly = true) Entity entity) {
      FreshStateMark.mark(entity, state);
      return state;
   }
}
