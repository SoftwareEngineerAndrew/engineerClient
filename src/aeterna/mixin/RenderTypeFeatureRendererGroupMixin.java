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

   // RenderType -> Draw memo. Groups are created per frame, so per-instance arrays were re-allocated every frame
   // (12.6 MB/s in prof). One render-thread table tagged with its owning group: a slot is valid only for that group.
   @Unique
   private static final RenderType[] AETERNA$TYPES = new RenderType[GROUP_CACHE_SIZE];

   @Unique
   private static final Draw[] AETERNA$DRAWS = new Draw[GROUP_CACHE_SIZE];

   @Unique
   private static final Object[] AETERNA$OWNERS = new Object[GROUP_CACHE_SIZE];

   // Single-thread table: the first thread to build groups owns it; any other thread (off-thread vertex prep) skips it.
   @Unique
   private static @Nullable Thread aeterna$tableThread;

   @Inject(method = "getVertexBuilder", at = @At("HEAD"), cancellable = true)
   private void aeterna$fastGroupBuilder(RenderType renderType, CallbackInfoReturnable<VertexConsumer> cir) {
      if (!Aeterna.enabled || !this.canReorder || !renderType.canConsolidateConsecutiveGeometry()) {
         return;
      }
      if (this.lastDraw != null && this.lastRenderType == renderType) {
         cir.setReturnValue(this.stagedBuffer.getVertexBuilder(this.lastDraw));
         return;
      }

      Thread current = Thread.currentThread();
      if (aeterna$tableThread == null) {
         aeterna$tableThread = current;
      } else if (aeterna$tableThread != current) {
         return;
      }
      int slot = ((FastHashHolder)(Object)renderType).aeterna$idHash() & GROUP_CACHE_MASK;
      if (AETERNA$OWNERS[slot] == this && AETERNA$TYPES[slot] == renderType) {
         Draw draw = AETERNA$DRAWS[slot];
         this.lastRenderType = renderType;
         this.lastDraw = draw;
         cir.setReturnValue(this.stagedBuffer.getVertexBuilder(draw));
         return;
      }

      Draw draw = this.getOrAddDraw(renderType);
      this.lastRenderType = renderType;
      this.lastDraw = draw;
      if (draw != null) {
         AETERNA$OWNERS[slot] = this;
         AETERNA$TYPES[slot] = renderType;
         AETERNA$DRAWS[slot] = draw;
      }
      cir.setReturnValue(this.stagedBuffer.getVertexBuilder(draw));
   }
}
