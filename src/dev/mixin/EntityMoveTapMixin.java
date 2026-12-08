package com.devgineerclient.mixin;
import com.devgineerclient.recorder.EntityCapture; import java.util.Optional; import net.minecraft.world.entity.Entity; import net.minecraft.world.entity.PositionPath; import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At; import org.spongepowered.asm.mixin.injection.Inject; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Entity.class)
public class EntityMoveTapMixin {
@Inject( method = "moveOrInterpolateTo(Lnet/minecraft/world/entity/PositionPath;FFZ)V", at = @At("HEAD"), require = 0, expect = 0 ) private void dc$recMove(PositionPath pos, float yRot, float xRot, boolean hasRotation, CallbackInfo ci) {
if (!EntityCapture.movesOn) return;
try { EntityCapture.onMove((Entity) (Object) this, Optional.ofNullable(pos == null ? null : pos.endPosition()), hasRotation ? Optional.of(yRot) : Optional.empty(), hasRotation ? Optional.of(xRot) : Optional.empty()); } catch (Throwable ignored) { }
}
}
