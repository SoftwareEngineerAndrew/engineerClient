package com.devgineerclient.mixin;
import com.devgineerclient.recorder.*; import net.minecraft.client.multiplayer.ClientLevel; import net.minecraft.core.BlockPos; import net.minecraft.core.particles.ParticleOptions;
import net.minecraft.world.entity.Entity; import net.minecraft.world.level.block.state.BlockState; import org.spongepowered.asm.mixin.Mixin; import org.spongepowered.asm.mixin.injection.*;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ClientLevel.class)
public abstract class ClientLevelMixin {
@Inject(method = "setServerVerifiedBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)V", at = @At("HEAD"), require = 0, expect = 0)
private void dc$serverBlockHead(BlockPos pos, BlockState state, int flags, CallbackInfo ci) { try { WorldCapture.sourceEnter("server"); } catch (Throwable ignored) {} }
@Inject(method = "setServerVerifiedBlockState(Lnet/minecraft/core/BlockPos;Lnet/minecraft/world/level/block/state/BlockState;I)V", at = @At("RETURN"), require = 0, expect = 0)
private void dc$serverBlockReturn(BlockPos pos, BlockState state, int flags, CallbackInfo ci) { try { WorldCapture.sourceExit(); } catch (Throwable ignored) {} }
@Inject(method = "handleBlockChangedAck(I)V", at = @At("HEAD"), require = 0, expect = 0) private void dc$ackHead(int sequence, CallbackInfo ci) { try { WorldCapture.sourceEnter("ack"); } catch (Throwable ignored) {} }
@Inject(method = "handleBlockChangedAck(I)V", at = @At("RETURN"), require = 0, expect = 0) private void dc$ackReturn(int sequence, CallbackInfo ci) { try { WorldCapture.sourceExit(); } catch (Throwable ignored) {} }
@Inject(method = "removeEntity(ILnet/minecraft/world/entity/Entity$RemovalReason;)V", at = @At("HEAD"), require = 0, expect = 0)
private void dc$recRemove(int id, Entity.RemovalReason reason, CallbackInfo ci) { try { EntityCapture.onLevelRemove((ClientLevel) (Object) this, id, reason); } catch (Throwable ignored) {} }
@Inject(method = "doAddParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V", at = @At("HEAD"), require = 0, expect = 0)
private void dc$particleRequested(ParticleOptions options, boolean force, boolean alwaysShow, double x, double y, double z, double dx, double dy, double dz, CallbackInfo ci) {
try { EffectsCapture.requested(options, force, alwaysShow, x, y, z, dx, dy, dz); } catch (Throwable ignored) {}
}
@Inject(method = "doAddParticle(Lnet/minecraft/core/particles/ParticleOptions;ZZDDDDDD)V", at = @At("RETURN"), require = 0, expect = 0)
private void dc$particleRequestDone(ParticleOptions options, boolean force, boolean alwaysShow, double x, double y, double z, double dx, double dy, double dz, CallbackInfo ci) { try { EffectsCapture.requestDone(); } catch (Throwable ignored) {} }
}
