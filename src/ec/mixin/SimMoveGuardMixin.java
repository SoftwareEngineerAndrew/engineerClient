package com.engineerclient.mixin;

import com.engineerclient.p3sim.SimServer;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import net.minecraft.network.protocol.game.ServerboundAcceptTeleportationPacket;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.ServerGamePacketListenerImpl;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.LevelReader;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

// Sim server + ADS world only (Hypixel never kicks/snaps for these; ADS mod has own copy). 26.x kicks "Invalid move player packet received" on 2nd position in same server tick or accept w/ no teleport waiting:
// sim lag layer releases held packets together (etherwarp accept + following pos hit both); ADS: client catching up after load hitch sends 2 pos/tick, kicked within 2s of join (2026-10-27).
// -> 2nd pos/tick taken like first (pre-26.x), stale accept dropped. No "moved wrongly" snap: sim world != client's (client-only blocks, puzzle/door blocks a tick apart);
// snap in etherwarp tick caused double etherwarp. Position taken as sent; NaN/out-of-world still disconnect, "moved too quickly" still snaps.
@Mixin(ServerGamePacketListenerImpl.class)
public class SimMoveGuardMixin {
    @Shadow public ServerPlayer player;
    @Shadow private boolean receivedPositionThisTick;
    @Shadow private Vec3 awaitingPositionFromClient;
    @Shadow private int awaitingTeleport;

    private boolean ec$simServer() {
        if (this.player == null) return false;
        net.minecraft.server.MinecraftServer srv = this.player.level().getServer();
        return srv != null && srv == SimServer.INSTANCE.getServer();
    }

    private boolean ec$simServerOnThread() {
        if (this.player == null) return false;
        net.minecraft.server.MinecraftServer srv = this.player.level().getServer();
        return srv != null && srv == SimServer.INSTANCE.getServer() && srv.isSameThread();
    }

    @Inject(method = "handleMovePlayer", at = @At("HEAD"))
    private void ec$allowSecondMove(ServerboundMovePlayerPacket packet, CallbackInfo ci) {
        if (ec$simServerOnThread()) this.receivedPositionThisTick = false;
    }

    @Inject(method = "handleAcceptTeleportPacket", at = @At("HEAD"), cancellable = true)
    private void ec$dropStaleAccept(ServerboundAcceptTeleportationPacket packet, CallbackInfo ci) {
        if (ec$simServerOnThread() && packet.id() == this.awaitingTeleport && this.awaitingPositionFromClient == null) {
            com.engineerclient.p3sim.Sim.leavePacket(this.player);
            ci.cancel();
        }
    }

    @WrapOperation(method = "handlePlayerPositionChange", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/level/ServerLevel;noCollision(Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;)Z"))
    private boolean ec$noWrongMoveSnap(ServerLevel level, Entity entity, AABB box, Operation<Boolean> original) {
        return !ec$simServer() && original.call(level, entity, box);
    }

    @WrapOperation(method = "handlePlayerPositionChange", at = @At(value = "INVOKE", target = "Lnet/minecraft/server/network/ServerGamePacketListenerImpl;isEntityCollidingWithAnythingNew(Lnet/minecraft/world/level/LevelReader;Lnet/minecraft/world/entity/Entity;Lnet/minecraft/world/phys/AABB;DDD)Z"))
    private boolean ec$noNewCollisionSnap(ServerGamePacketListenerImpl self, LevelReader level, Entity entity, AABB box, double x, double y, double z, Operation<Boolean> original) {
        return !ec$simServer() && original.call(self, level, entity, box, x, y, z);
    }
}
