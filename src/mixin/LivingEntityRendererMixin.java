package com.engineerclient.mixin;
import com.engineerclient.render.ScoreboardNametags; import com.engineerclient.render.Visibility; import com.llamalad7.mixinextras.injector.ModifyReturnValue;
import net.minecraft.client.renderer.entity.LivingEntityRenderer; import net.minecraft.client.renderer.entity.state.LivingEntityRenderState; import net.minecraft.world.entity.LivingEntity;
import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(LivingEntityRenderer.class)
public class LivingEntityRendererMixin {
@ModifyReturnValue(method = "shouldShowName(Lnet/minecraft/world/entity/LivingEntity;D)Z", at = @At("RETURN")) private boolean ec$dinnerbone(boolean shown, LivingEntity entity, double distanceSq) { return shown && !ScoreboardNametags.dinnerbone(entity); }
@Inject(method = "extractRenderState(Lnet/minecraft/world/entity/LivingEntity;Lnet/minecraft/client/renderer/entity/state/LivingEntityRenderState;F)V", at = @At("TAIL"))
private void ec$hideHurt(LivingEntity entity, LivingEntityRenderState state, float partialTick, CallbackInfo ci) { if (Visibility.INSTANCE.hidesHurt()) state.hasRedOverlay = false; }
}
