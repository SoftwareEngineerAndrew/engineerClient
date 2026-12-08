package com.engineerclient.mixin;
import com.engineerclient.p3sim.*; import com.llamalad7.mixinextras.injector.wrapoperation.*; import net.minecraft.network.protocol.game.*; import net.minecraft.server.level.*;
import net.minecraft.server.network.ServerGamePacketListenerImpl; import net.minecraft.world.entity.Entity; import net.minecraft.world.level.LevelReader; import net.minecraft.world.phys.*;
import org.spongepowered.asm.mixin.*; import org.spongepowered.asm.mixin.injection.*; import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
@Mixin(ServerGamePacketListenerImpl.class)
public class ServerGamePacketListenerImplMixin {
@Shadow public ServerPlayer player; @Shadow private boolean receivedPositionThisTick; @Shadow private Vec3 awaitingPositionFromClient; @Shadow private int awaitingTeleport;
@Unique private boolean ec$simServer() { return player != null && SimServer.INSTANCE.getServer() != null && player.level().getServer() == SimServer.INSTANCE.getServer(); }
@Inject(method = "/^handle/", at = @At("HEAD"), require = 0) private void ec$simActorIn(CallbackInfo ci) { Sim.enterPacket(this.player); }
@Inject(method = "/^handle/", at = @At("RETURN"), require = 0) private void ec$simActorOut(CallbackInfo ci) { Sim.leavePacket(this.player); }
@Inject(method = "handleMovePlayer", at = @At("HEAD")) private void ec$allowSecondMove(ServerboundMovePlayerPacket packet, CallbackInfo ci) { if (ec$simServer()) this.receivedPositionThisTick = false; }
@Inject(method = "handleAcceptTeleportPacket", at = @At("HEAD"), cancellable = true)
private void ec$dropStaleAccept(ServerboundAcceptTeleportationPacket packet, CallbackInfo ci) { if (ec$simServer() && packet.id() == this.awaitingTeleport && this.awaitingPositionFromClient == null) ci.cancel(); }
@WrapOperation(method = "handlePlayerPositionChange", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;noCollision(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Z"))
private boolean ec$noWrongMoveSnap(ServerLevel level, Entity entity, AABB box, Operation<Boolean> original) { return !ec$simServer() && original.call(level, entity, box); }
@WrapOperation(method = "handlePlayerPositionChange", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;isEntityCollidingWithAnythingNew(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;DDD)Z"))
private boolean ec$noNewCollisionSnap(ServerGamePacketListenerImpl self, LevelReader level, Entity entity, AABB box, double x, double y, double z, Operation<Boolean> original) { return !ec$simServer() && original.call(self, level, entity, box, x, y, z); }
@Inject(method = "handleUseItem", at = @At("HEAD")) private void ec$priorRot(ServerboundUseItemPacket packet, CallbackInfo ci) { Fight.noteUseItem(this.player); } }
