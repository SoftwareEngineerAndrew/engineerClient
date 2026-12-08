package com.engineerclient.mixin;
import com.adm.features.impl.dungeon.LeapMenu; import com.adm.features.impl.render.Camera; import com.engineerclient.p3sim.SimServer; import com.engineerclient.render.Visibility;
import com.llamalad7.mixinextras.injector.ModifyReturnValue; import net.minecraft.client.Minecraft; import net.minecraft.core.BlockPos; import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Portal; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(Entity.class)
public abstract class EntityMixin {
@Inject(method = "onPassengerTurned", at = @At("HEAD")) private void ec$ridingInputFix(Entity passenger, CallbackInfo ci) { Camera.onPassengerTurned(passenger, ((Entity) (Object) this).getYRot()); }
@Inject(method = "turn", at = @At("HEAD"), cancellable = true) private void ec$leapTurn(double xo, double yo, CallbackInfo ci) { if ((Object) this != Minecraft.getInstance().player || !LeapMenu.locked()) return; LeapMenu.turn(xo, yo); ci.cancel(); }
@Inject(method = "setAsInsidePortal", at = @At("HEAD"), cancellable = true) private void ec$noPortalsInSim(Portal portal, BlockPos pos, CallbackInfo ci) { if (SimServer.isSimLevel(((Entity) (Object) this).level())) ci.cancel(); }
@ModifyReturnValue(method = "isCurrentlyGlowing", at = @At("RETURN")) private boolean ec$disableGlowing(boolean glowing) { return glowing && !Visibility.INSTANCE.disablesGlowing(); } }
