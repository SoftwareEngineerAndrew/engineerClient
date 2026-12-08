package com.engineerclient.mixin;
import com.engineerclient.p3sim.P3Sim; import com.engineerclient.render.ItemAnimations; import com.engineerclient.render.Visibility; import net.minecraft.client.Minecraft; import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder; import net.minecraft.world.InteractionHand; import net.minecraft.world.effect.*; import net.minecraft.world.entity.LivingEntity; import net.minecraft.world.entity.decoration.Mannequin;
import net.minecraft.world.item.component.SwingAnimation; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(LivingEntity.class)
public class LivingEntityMixin {
@Unique private boolean ec$simBot() { return (Object) this instanceof Mannequin && P3Sim.getInSim(); } @Inject(method = "swing(Lnet/minecraft/world/InteractionHand;Lnet/minecraft/world/item/component/SwingAnimation;Z)Z", at = @At("HEAD"))
private void ec$startSwing(InteractionHand hand, SwingAnimation animation, boolean broadcast, CallbackInfoReturnable<Boolean> cir) { if ((Object) this instanceof LocalPlayer) ItemAnimations.swingStarted(); }
@Inject(method = "getEffectBlendFactor", at = @At("HEAD"), cancellable = true)
private void ec$noNausea(Holder<MobEffect> effect, float partialTick, CallbackInfoReturnable<Float> cir) { if (effect == MobEffects.NAUSEA && (Object) this == Minecraft.getInstance().player && Visibility.hidesNausea()) cir.setReturnValue(0f); }
@Inject(method = "isPushable", at = @At("HEAD"), cancellable = true) private void ec$notPushable(CallbackInfoReturnable<Boolean> cir) { if (ec$simBot()) cir.setReturnValue(false); }
@Inject(method = "isPickable", at = @At("HEAD"), cancellable = true) private void ec$notPickable(CallbackInfoReturnable<Boolean> cir) { if (ec$simBot()) cir.setReturnValue(false); }
@Inject(method = "pushEntities", at = @At("HEAD"), cancellable = true) private void ec$noPushing(CallbackInfo ci) { if (ec$simBot()) ci.cancel(); } }
