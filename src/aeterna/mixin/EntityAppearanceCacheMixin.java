package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.v2.WrapWithCondition;
import com.llamalad7.mixinextras.sugar.Local;
import io.github.aeterna.RenderStateCache;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Redirect;

// Appearance inputs of live (in-place refreshed) entity states: name tag and light are recomputed only when their
// inputs change. Outside a live refresh both are pass-through. Both run for every entity extract, so neither allocates
// (a wrapped call boxes its arguments): the light is a @Redirect, no installed mod targets that call.
@Mixin(EntityRenderer.class)
abstract class EntityAppearanceCacheMixin {
   @WrapWithCondition(
      method = "extractRenderState",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;extractNameTags(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;F)V"
      )
   )
   private boolean aeterna$changeCachedNameTags(EntityRenderer<?, ?> self, Entity entity, EntityRenderState state, float partialTick) {
      return RenderStateCache.nameTagsDue(entity, self, state);
   }

   @SuppressWarnings({"unchecked", "rawtypes"})
   @Redirect(
      method = "extractRenderState",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderer;getPackedLightCoords(Lnet/minecraft/world/entity/Entity;F)I"
      )
   )
   private int aeterna$changeCachedLight(EntityRenderer self, Entity entity, float partialTick, @Local(argsOnly = true) EntityRenderState state) {
      return RenderStateCache.lightDue(entity, state) ? self.getPackedLightCoords(entity, partialTick) : state.lightCoords;
   }
}
