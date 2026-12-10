package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.Aeterna;
import io.github.aeterna.FastHashHolder;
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
   private boolean canReorder;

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

   // Runs only when vanilla's consecutive-type fast path in getVertexBuilder missed; a hit skips RenderType.prepare (two allocations)
   // and the indexOf scan.
   @Inject(method = "getOrAddDraw", at = @At("HEAD"), cancellable = true)
   private void aeterna$memoDraw(RenderType renderType, CallbackInfoReturnable<Draw> cir) {
      if (!Aeterna.enabled || !this.canReorder || !renderType.canConsolidateConsecutiveGeometry()) {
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
         cir.setReturnValue(AETERNA$DRAWS[slot]);
      }
   }

   @ModifyReturnValue(method = "getOrAddDraw", at = @At("RETURN"))
   private Draw aeterna$rememberDraw(Draw draw, @Local(argsOnly = true) RenderType renderType) {
      if (draw != null && Aeterna.enabled && this.canReorder && renderType.canConsolidateConsecutiveGeometry() && aeterna$tableThread == Thread.currentThread()) {
         int slot = ((FastHashHolder)(Object)renderType).aeterna$idHash() & GROUP_CACHE_MASK;
         AETERNA$OWNERS[slot] = this;
         AETERNA$TYPES[slot] = renderType;
         AETERNA$DRAWS[slot] = draw;
      }
      return draw;
   }
}
