package io.github.aeterna.mixin;

import com.mojang.blaze3d.vertex.VertexConsumer;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FastHashHolder;
import net.minecraft.client.renderer.StagedVertexBuffer;
import net.minecraft.client.renderer.StagedVertexBuffer.Draw;
import net.minecraft.client.renderer.rendertype.RenderType;
import org.jspecify.annotations.Nullable;
import org.spongepowered.asm.mixin.Final;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class RenderTypeFeatureRendererGroupMixin {
   @Unique
   private static final int GROUP_CACHE_SIZE = 64;
   @Unique
   private static final int GROUP_CACHE_MASK = GROUP_CACHE_SIZE - 1;

   @Shadow
   @Final
   private StagedVertexBuffer stagedBuffer;

   @Shadow
   @Final
   private boolean canReorder;

   @Shadow
   private @Nullable RenderType lastRenderType;

   @Shadow
   private @Nullable Draw lastDraw;

   @Shadow
   protected abstract Draw getOrAddDraw(RenderType renderType);

   @Unique
   private RenderType @Nullable [] aeterna$cachedTypes;

   @Unique
   private Draw @Nullable [] aeterna$cachedDraws;

   @Inject(method = "getVertexBuilder", at = @At("HEAD"), cancellable = true)
   private void aeterna$fastGroupBuilder(RenderType renderType, CallbackInfoReturnable<VertexConsumer> cir) {
      if (!Aeterna.enabled || !this.canReorder || !renderType.canConsolidateConsecutiveGeometry()) {
         return;
      }
      if (this.lastDraw != null && this.lastRenderType == renderType) {
         cir.setReturnValue(this.stagedBuffer.getVertexBuilder(this.lastDraw));
         return;
      }

      int slot = ((FastHashHolder)(Object)renderType).aeterna$idHash() & GROUP_CACHE_MASK;
      RenderType[] types = this.aeterna$cachedTypes;
      Draw[] draws = this.aeterna$cachedDraws;
      if (types != null && draws != null && types[slot] == renderType) {
         Draw draw = draws[slot];
         this.lastRenderType = renderType;
         this.lastDraw = draw;
         cir.setReturnValue(this.stagedBuffer.getVertexBuilder(draw));
         return;
      }

      Draw draw = this.getOrAddDraw(renderType);
      this.lastRenderType = renderType;
      this.lastDraw = draw;
      if (draw != null) {
         if (types == null) {
            types = new RenderType[GROUP_CACHE_SIZE];
            draws = new Draw[GROUP_CACHE_SIZE];
            this.aeterna$cachedTypes = types;
            this.aeterna$cachedDraws = draws;
         }
         types[slot] = renderType;
         draws[slot] = draw;
      }
      cir.setReturnValue(this.stagedBuffer.getVertexBuilder(draw));
   }
}
