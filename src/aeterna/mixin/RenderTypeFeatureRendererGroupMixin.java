package io.github.aeterna.mixin;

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
import org.spongepowered.asm.mixin.injection.Coerce;
import org.spongepowered.asm.mixin.injection.Redirect;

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

   @Shadow
   private Draw getOrAddDraw(RenderType renderType) {
      throw new AssertionError();
   }

   // getVertexBuilder's call, reached only when vanilla's consecutive-type fast path missed; a hit skips getOrAddDraw (RenderType.prepare's
   // two allocations and the indexOf scan). A @Redirect, not a cancellable @Inject: the callback object was allocated per call
   // (1.7 MB/s). Its only caller; the receiver is always this.
   @Redirect(
      method = "getVertexBuilder",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/feature/RenderTypeFeatureRenderer$Group;getOrAddDraw(Lnet/minecraft/client/renderer/rendertype/RenderType;)Lnet/minecraft/client/renderer/StagedVertexBuffer$Draw;"
      )
   )
   private Draw aeterna$memoDraw(@Coerce Object group, RenderType renderType) {
      if (!Aeterna.enabled || !this.canReorder || !renderType.canConsolidateConsecutiveGeometry()) {
         return this.getOrAddDraw(renderType);
      }
      Thread current = Thread.currentThread();
      if (aeterna$tableThread == null) {
         aeterna$tableThread = current;
      } else if (aeterna$tableThread != current) {
         return this.getOrAddDraw(renderType);
      }
      int slot = ((FastHashHolder)(Object)renderType).aeterna$idHash() & GROUP_CACHE_MASK;
      if (AETERNA$OWNERS[slot] == this && AETERNA$TYPES[slot] == renderType) {
         return AETERNA$DRAWS[slot];
      }
      Draw draw = this.getOrAddDraw(renderType);
      if (draw != null) {
         AETERNA$OWNERS[slot] = this;
         AETERNA$TYPES[slot] = renderType;
         AETERNA$DRAWS[slot] = draw;
      }
      return draw;
   }
}
