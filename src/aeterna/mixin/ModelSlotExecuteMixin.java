package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.sugar.Local;
import com.mojang.renderpearl.api.commands.RenderPass;
import io.github.aeterna.gpu.RetainedModelEngine;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer;
import net.minecraft.client.renderer.oit.OitStage;
import net.minecraft.client.renderer.rendertype.PreparedRenderType;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.ModifyArg;

// Project J: a draw slot carrying RetainedModelEngine's instanced parts draws them right where vanilla draws the slot (same group,
// phase, OIT stage, and position among the group's render types). Returns the slot's draw (vanilla draws its vertices after the
// runs) or an empty draw when the engine drew the slot's vanilla ranges itself, interleaved with the runs in submission order.
@Mixin(RenderTypeFeatureRenderer.class)
abstract class ModelSlotExecuteMixin {
   @ModifyArg(
      method = "executeGroup",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/StagedVertexBuffer;getExecuteInfo(Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;)Lnet/minecraft/client/renderer/StagedVertexBuffer$ExecuteInfo;"
      )
   )
   private StagedVertexBuffer.Draw aeterna$drawInstancedParts(
      StagedVertexBuffer.Draw draw,
      @Local(argsOnly = true) OitStage stage,
      @Local(argsOnly = true) RenderPass renderPass,
      @Local PreparedRenderType renderType
   ) {
      return RetainedModelEngine.executeSlot(draw, stage, renderPass, renderType);
   }
}
