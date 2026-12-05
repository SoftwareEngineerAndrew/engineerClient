package com.engineerclient.mixin;

import com.engineerclient.p3sim.P3Sim;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderDispatcher;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfoReturnable;

// P3 Sim half of Visibility Hide Players: sim party are mannequins, not players -> P3Sim.hideBot applies same rule. Sim only.
@Mixin(EntityRenderDispatcher.class)
public class HideBotsSimMixin {
    @Inject(method = "shouldRender", at = @At("HEAD"), cancellable = true)
    private <E extends Entity> void ec$hideSimBots(E entity, Frustum frustum, double x, double y, double z, float partialTicks, CallbackInfoReturnable<Boolean> cir) {
        if (P3Sim.hideBot(entity)) cir.setReturnValue(false);
    }
}
