package io.github.aeterna.mixin;
import com.mojang.blaze3d.vertex.VertexConsumer; import io.github.aeterna.*; import net.minecraft.client.renderer.StagedVertexBuffer; import net.minecraft.client.renderer.StagedVertexBuffer.Draw; import net.minecraft.client.renderer.rendertype.RenderType; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

@Mixin(targets = "net.minecraft.client.renderer.feature.RenderTypeFeatureRenderer$Group")
abstract class RenderTypeFeatureRendererGroupMixin {
   @Unique private static final int GROUP_CACHE_SIZE = 64, GROUP_CACHE_MASK = 63;
   @Shadow @Final private StagedVertexBuffer stagedBuffer;
   @Shadow @Final private boolean canReorder;
   @Shadow private @Nullable RenderType lastRenderType;
   @Shadow private @Nullable Draw lastDraw;
   @Shadow protected abstract Draw getOrAddDraw(RenderType renderType);
   @Unique private RenderType @Nullable [] aeterna$cachedTypes;
   @Unique private Draw @Nullable [] aeterna$cachedDraws;

   @Inject(method = "getVertexBuilder", at = @At("HEAD"), cancellable = true)
   private void aeterna$fastGroupBuilder(RenderType rt, CallbackInfoReturnable<VertexConsumer> cir) {
      if (!Aeterna.enabled || !this.canReorder || !rt.canConsolidateConsecutiveGeometry()) return;
      if (this.lastDraw != null && this.lastRenderType == rt) { cir.setReturnValue(this.stagedBuffer.getVertexBuilder(this.lastDraw)); return; }
      int slot = ((FastHashHolder)(Object)rt).aeterna$idHash() & GROUP_CACHE_MASK;
      RenderType[] types = this.aeterna$cachedTypes; Draw[] draws = this.aeterna$cachedDraws;
      if (types != null && draws != null && types[slot] == rt) {
         Draw d = draws[slot]; this.lastRenderType = rt; this.lastDraw = d;
         cir.setReturnValue(this.stagedBuffer.getVertexBuilder(d)); return;
      }
      Draw d = this.getOrAddDraw(rt);
      this.lastRenderType = rt; this.lastDraw = d;
      if (d != null) {
         if (types == null) { types = new RenderType[GROUP_CACHE_SIZE]; draws = new Draw[GROUP_CACHE_SIZE]; this.aeterna$cachedTypes = types; this.aeterna$cachedDraws = draws; }
         types[slot] = rt; draws[slot] = d;
      }
      cir.setReturnValue(this.stagedBuffer.getVertexBuilder(d));
   }
}
