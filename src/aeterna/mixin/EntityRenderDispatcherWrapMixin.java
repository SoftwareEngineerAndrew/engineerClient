package io.github.aeterna.mixin;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import io.github.aeterna.FastRendererAccess; import net.minecraft.client.renderer.entity.*; import net.minecraft.client.renderer.entity.state.EntityRenderState; import net.minecraft.world.entity.Entity; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.At;

@Mixin(EntityRenderDispatcher.class)
abstract class EntityRenderDispatcherWrapMixin {
   @WrapOperation(method = "shouldRender(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/culling/Frustum;DDDF)Z", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;getRenderer(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;"))
   private EntityRenderer<?, ?> aeterna$fastShouldRenderRenderer(EntityRenderDispatcher d, Entity e, Operation<EntityRenderer<?, ?>> o) {
      return d == (Object)this ? ((FastRendererAccess)this).aeterna$fastRendererAccess(e) : o.call(d, e);
   }

   @WrapOperation(method = "extractEntity(Lnet/minecraft/world/entity/Entity;F)Lnet/minecraft/client/renderer/entity/state/EntityRenderState;", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;getRenderer(Lnet/minecraft/world/entity/Entity;)Lnet/minecraft/client/renderer/entity/EntityRenderer;"))
   private EntityRenderer<?, ?> aeterna$fastExtractRenderer(EntityRenderDispatcher d, Entity e, Operation<EntityRenderer<?, ?>> o) {
      return d == (Object)this ? ((FastRendererAccess)this).aeterna$fastRendererAccess(e) : o.call(d, e);
   }

   @WrapOperation(method = "submit(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;Lnet/minecraft/client/renderer/state/level/CameraRenderState;DDDLcom/mojang/blaze3d/vertex/PoseStack;Lnet/minecraft/client/renderer/SubmitNodeCollector;)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/renderer/entity/EntityRenderDispatcher;getRenderer(Lnet/minecraft/client/renderer/entity/state/EntityRenderState;)Lnet/minecraft/client/renderer/entity/EntityRenderer;"))
   private EntityRenderer<?, ?> aeterna$fastSubmitRenderer(EntityRenderDispatcher d, EntityRenderState s, Operation<EntityRenderer<?, ?>> o) {
      return d == (Object)this ? ((FastRendererAccess)this).aeterna$fastStateRendererAccess(s) : o.call(d, s);
   }
}
