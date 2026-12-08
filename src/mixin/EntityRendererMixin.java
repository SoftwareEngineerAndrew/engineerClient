package com.engineerclient.mixin;
import com.engineerclient.misc.Zpew; import com.engineerclient.render.ScoreboardNametags; import com.engineerclient.render.Visibility; import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.sugar.Local; import net.minecraft.client.Minecraft; import net.minecraft.client.renderer.entity.EntityRenderer; import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.world.entity.Entity; import net.minecraft.world.phys.Vec3; import org.objectweb.asm.Opcodes; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(EntityRenderer.class)
public abstract class EntityRendererMixin {
@ModifyExpressionValue(method = "extractNameTags(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/client/renderer/entity/state/EntityRenderState;FDD)V", at = @At(value = "INVOKE", target = "Lnet/minecraft/util/Mth;square(D)D"))
private double ec$ownRange(double rangeSq, @Local(argsOnly = true) Entity entity) { return ScoreboardNametags.ownTag(entity) ? Double.POSITIVE_INFINITY : rangeSq; }
@ModifyExpressionValue(method = "extractRenderState", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;displayFireAnimation()Z"))
private boolean ec$hideEntityFire(boolean onFire) { return onFire && !Visibility.INSTANCE.hidesEntityFire(); }
@Inject(method = "extractRenderState", at = @At(value = "FIELD", target = "Lnet/minecraft/client/renderer/entity/state/EntityRenderState;z:D", opcode = Opcodes.PUTFIELD, shift = At.Shift.AFTER))
private void ec$zpewModel(Entity entity, EntityRenderState state, float partialTick, CallbackInfo ci) {
if (entity != Minecraft.getInstance().player) return;
Vec3 pos = Zpew.cameraPos();
if (pos == null) return;
state.x = pos.x; state.y = pos.y; state.z = pos.z;
}
}
