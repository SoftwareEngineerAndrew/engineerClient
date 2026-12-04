package io.github.aeterna.mixin;

import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import io.github.aeterna.FastRendererAccess;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

/**
 * Wraps EntityRenderDispatcher.getRenderer(...) lookups when Polydium's MixinEntityRendererCache
 * is not present; skipped by AeternaMixinPlugin when Polydium is installed.
 */
@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherWrapMixin {
   @WrapOperation(
      method = "shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;getRenderer(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;"
      )
   )
   private EntityRenderer<?, ?> aeterna$fastShouldRenderRenderer(
      EntityRenderDispatcher dispatcher, Entity entity, Operation<EntityRenderer<?, ?>> original
   ) {
      return dispatcher == (Object)this
         ? ((FastRendererAccess)this).aeterna$fastRendererAccess(entity)
         : original.call(dispatcher, entity);
   }

   @WrapOperation(
      method = "extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;getRenderer(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;"
      )
   )
   private EntityRenderer<?, ?> aeterna$fastExtractRenderer(
      EntityRenderDispatcher dispatcher, Entity entity, Operation<EntityRenderer<?, ?>> original
   ) {
      return dispatcher == (Object)this
         ? ((FastRendererAccess)this).aeterna$fastRendererAccess(entity)
         : original.call(dispatcher, entity);
   }

   @WrapOperation(
      method = "submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V",
      at = @At(
         value = "INVOKE",
         target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;getRenderer(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)Lnet/minecraft/client/renderer/entity/EntityRenderer;"
      )
   )
   private EntityRenderer<?, ?> aeterna$fastSubmitRenderer(
      EntityRenderDispatcher dispatcher, EntityRenderState state, Operation<EntityRenderer<?, ?>> original
   ) {
      return dispatcher == (Object)this
         ? ((FastRendererAccess)this).aeterna$fastStateRendererAccess(state)
         : original.call(dispatcher, state);
   }
}
