package com.engineerclient.mixin;
import com.engineerclient.misc.ItemHighlight; import com.engineerclient.p3sim.P3Sim; import com.engineerclient.render.Visibility; import com.engineerclient.secretping.EarlyPickup;
import com.engineerclient.skyblock.Arrows; import com.llamalad7.mixinextras.injector.ModifyReturnValue; import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher; import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.animal.sheep.Sheep; import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;
@Mixin(EntityRenderDispatcher.class)
public class EntityRenderDispatcherMixin {
@Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
private <E extends Entity> void ec$hideTaken(E entity, Frustum frustum, double x, double y, double z, float partialTicks, CallbackInfoReturnable<Boolean> cir) { if (EarlyPickup.hides(entity) || P3Sim.hideBot(entity)) cir.setReturnValue(false); }
@ModifyReturnValue(method = "shouldRender", at = @At("RETURN")) private <E extends Entity> boolean ec$hideEntities(boolean shown, E entity, Frustum frustum, double x, double y, double z, float partialTicks) { if (!shown) return false;
if (entity instanceof AbstractArrow arrow) { boolean inGround = ((ArrowInGroundInvoker) arrow).ec$isInGround(); return !(Arrows.INSTANCE.hidesGroundedArrows() && inGround || Arrows.INSTANCE.hidesOwnArrow(arrow, inGround)); }
if (entity instanceof ItemEntity item) return !ItemHighlight.INSTANCE.hides(item);
return !(entity instanceof Sheep) || !Visibility.INSTANCE.hidesSheep();
}
}
