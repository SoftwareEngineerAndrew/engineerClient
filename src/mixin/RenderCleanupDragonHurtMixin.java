package com.engineerclient.mixin;

import com.engineerclient.render.Visibility;
import net.minecraft.client.renderer.entity.EnderDragonRenderer;
import net.minecraft.client.renderer.entity.state.EnderDragonRenderState;
import net.minecraft.world.entity.boss.enderdragon.EnderDragon;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Dragon renderer isn't a LivingEntityRenderer -> RenderCleanupHurtMixin misses it; own hasRedOverlay, packed in submit.
@Mixin(EnderDragonRenderer.class)
public class RenderCleanupDragonHurtMixin {
    @Inject(method = "extractRenderState(Lnet/minecraft/world/entity/boss/enderdragon/EnderDragon;Lnet/minecraft/client/renderer/entity/state/EnderDragonRenderState;F)V", at = @At("TAIL"))
    private void ec$hideHurt(EnderDragon dragon, EnderDragonRenderState state, float partialTick, CallbackInfo ci) {
        if (Visibility.INSTANCE.hidesHurt()) state.hasRedOverlay = false;
    }
}
