package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import io.github.aeterna.*; import io.github.aeterna.culling.*; import net.minecraft.client.*; import net.minecraft.client.multiplayer.ClientLevel; import net.minecraft.client.renderer.culling.Frustum; import net.minecraft.client.renderer.entity.state.EntityRenderState; import net.minecraft.client.renderer.extract.LevelExtractor; import net.minecraft.client.renderer.state.level.LevelRenderState; import net.minecraft.world.entity.Entity; import org.jspecify.annotations.Nullable; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.*;

@Mixin(LevelExtractor.class)
abstract class LevelExtractorMixin {
   @Shadow private @Nullable ClientLevel level;

   @Inject(method = "extractEntity", at = @At("HEAD"), cancellable = true) private void aeterna$reuse(Entity e, float pt, CallbackInfoReturnable<EntityRenderState> cir) {
      EntityRenderState c = RenderStateCache.reuse(e, pt);
      if (c != null) { MotionProbe.drawn(e, c, true); cir.setReturnValue(c); }
   }

   @Inject(method = "extractEntity", at = @At("RETURN")) private void aeterna$remember(Entity e, float pt, CallbackInfoReturnable<EntityRenderState> cir) {
      EntityRenderState s = (EntityRenderState)cir.getReturnValue();
      if (s instanceof SubmitHolder h && !h.aeterna$nametagChecked()) { h.aeterna$setNametagVisible(s.nameTag == null || s.outlineColor != 0 || NameTagVisibility.isEntityNametagVisible(e, s.nameTag)); return; }
      MotionProbe.drawn(e, s, false); RenderStateCache.remember(e, s, pt);
   }

   @Inject(method = "extractVisibleEntities", at = @At("HEAD")) private void aeterna$beginSpatialExtract(Camera c, Frustum f, DeltaTracker dt, LevelRenderState rs, CallbackInfo ci) {
      if (this.level != null) SpatialVisibilityCache.beginExtract(this.level, c, f);
   }

   @WrapOperation(method = "extractVisibleEntities", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/extract/LevelExtractor;isEntityVisible(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDFJ)Z"))
   private boolean aeterna$fastEntityVisible(LevelExtractor self, Entity e, Frustum f, double cx, double cy, double cz, float ds, long gt, Operation<Boolean> orig) {
      if (com.engineerclient.culling.EntityCulling.cullsEntity(e)) return false;
      int d = SpatialVisibilityCache.tryFastVisibility(e, f, cx, cy, cz);
      return d != SpatialVisibilityCache.DECISION_FALLBACK ? d == SpatialVisibilityCache.DECISION_SHOW_VANILLA : orig.call(self, e, f, cx, cy, cz, ds, gt);
   }
}
