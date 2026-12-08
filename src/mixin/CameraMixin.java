package com.engineerclient.mixin;
import com.adm.features.impl.dungeon.LeapMenu; import com.engineerclient.misc.Zpew; import com.engineerclient.render.Visibility; import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.*; import com.llamalad7.mixinextras.sugar.Local; import net.minecraft.client.Camera; import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer; import net.minecraft.core.Holder; import net.minecraft.util.Mth; import net.minecraft.world.effect.*; import net.minecraft.world.entity.*;
import net.minecraft.world.level.*; import net.minecraft.world.phys.*; import org.joml.Vector3f; import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.*;
@Mixin(Camera.class)
public abstract class CameraMixin {
@Shadow private float eyeHeight; @Shadow private float eyeHeightOld; @Shadow private Entity entity; @Shadow private boolean detached;
@Shadow private Level level; @Shadow private Vec3 position; @Shadow @Final private Vector3f forwards; @Shadow protected abstract void move(float forward, float up, float left);
@Shadow private float getMaxZoom(float distance) { throw new AssertionError(); } @Inject(method = "tick", at = @At("TAIL")) private void ec$instantSneak(CallbackInfo ci) {
boolean instant = com.adm.features.impl.render.Camera.instantSneak();
if (entity == null || !instant && !com.adm.features.impl.render.Camera.fastSneak()) return;
eyeHeight = instant && com.adm.features.impl.render.Camera.legacySneakHeight() && entity.getPose() == Pose.CROUCHING ? 1.54f : entity.getEyeHeight();
if (instant) eyeHeightOld = eyeHeight;
}
@Inject(method = "alignWithEntity", at = @At("RETURN")) private void ec$offset(float partialTicks, CallbackInfo ci) { if (detached) return;
float offset = com.adm.features.impl.render.Camera.offsetBlocks();
if (offset < 0f) move(-getMaxZoom(-offset), 0f, 0f); else if (offset > 0f) move(ec$maxForward(offset), 0f, 0f);
}
@Unique private float ec$maxForward(float distance) { for (int i = 0; i < 8; i++) { float x = (i & 1) * 2 - 1, y = (i >> 1 & 1) * 2 - 1, z = (i >> 2 & 1) * 2 - 1;
Vec3 from = position.add(x * 0.1f, y * 0.1f, z * 0.1f);
HitResult hit = level.clip(new ClipContext(from, from.add(forwards.x * distance, forwards.y * distance, forwards.z * distance), ClipContext.Block.VISUAL, ClipContext.Fluid.NONE, entity));
if (hit.getType() == HitResult.Type.MISS) continue;
float d = (float) hit.getLocation().distanceToSqr(position);
if (d < Mth.square(distance)) distance = Mth.sqrt(d);
}
return distance;
}
@ModifyExpressionValue(method = "alignWithEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getViewYRot(F)F"))
private float ec$rideYaw(float yaw) { return com.adm.features.impl.render.Camera.usesLiveRideAngles(entity) ? entity.getYRot() : yaw; }
@ModifyExpressionValue(method = "alignWithEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;getViewXRot(F)F"))
private float ec$ridePitch(float pitch) { return com.adm.features.impl.render.Camera.usesLiveRideAngles(entity) ? entity.getXRot() : pitch; }
@WrapOperation(method = "alignWithEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setRotation(FF)V"))
private void ec$leapView(Camera camera, float yRot, float xRot, Operation<Void> original, @Local(argsOnly = true) float partialTicks) {
float[] look = LeapMenu.visualLook(partialTicks);
LocalPlayer player = Minecraft.getInstance().player;
if (look == null || player == null) { original.call(camera, yRot, xRot); return; }
boolean front = Math.abs(xRot - player.getViewXRot(partialTicks)) > 0.01f || Math.abs(yRot - player.getViewYRot(partialTicks)) > 0.01f;
if (front) original.call(camera, look[0] + 180f, -look[1]); else original.call(camera, look[0], look[1]);
}
@Redirect(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/LivingEntity;hasEffect(Lnet/minecraft/core/Holder;)Z"))
private boolean ec$skyBlindness(LivingEntity entity, Holder<MobEffect> effect) { return !(effect == MobEffects.BLINDNESS && Visibility.hidesBlindness()) && entity.hasEffect(effect); }
@Inject(method = "calculateFov(F)F", at = @At("RETURN"), cancellable = true) private void ec$zoom(float partialTick, CallbackInfoReturnable<Float> cir) { cir.setReturnValue(com.adm.features.impl.render.Camera.zoomFov(cir.getReturnValueF())); }
@WrapOperation(method = "alignWithEntity", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/Camera;setPosition(DDD)V"))
private void ec$zpewPosition(Camera camera, double x, double y, double z, Operation<Void> original, @Local(argsOnly = true) float partialTicks) {
Vec3 pos = Zpew.cameraPos();
if (pos == null) original.call(camera, x, y, z); else original.call(camera, pos.x, pos.y + Mth.lerp(partialTicks, eyeHeightOld, eyeHeight), pos.z);
}
}
