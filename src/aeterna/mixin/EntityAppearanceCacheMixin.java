package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.RenderStateCache;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

// Appearance inputs of live (in-place refreshed) entity states: name tag and light are recomputed only when their
// inputs change. Outside a live refresh both wraps are pass-through.
@Mixin(EntityRenderer.class)
abstract class EntityAppearanceCacheMixin {
   @WrapOperation(
      method = "extractRenderState",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;extractNameTags(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V"
      )
   )
   private void aeterna$changeCachedNameTags(EntityRenderer<?, ?> self, Entity entity, EntityRenderState state, float partialTick, Operation<Void> original) {
      if (RenderStateCache.nameTagsDue(entity, self, state)) {
         original.call(self, entity, state, partialTick);
      }
   }

   @WrapOperation(
      method = "extractRenderState",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;getPackedLightCoords(Lnet/minecraft/world/entity/Entity;F)I"
      )
   )
   private int aeterna$changeCachedLight(
      EntityRenderer<?, ?> self, Entity entity, float partialTick, Operation<Integer> original, @Local(argsOnly = true) EntityRenderState state
   ) {
      return RenderStateCache.lightDue(entity, state) ? original.call(self, entity, partialTick) : state.lightCoords;
   }
}
