package com.adm.mixin.mixins;

import com.adm.events.core.EventBus;
import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import com.llamalad7.mixinextras.injector.wrapoperation.Operation;
import com.llamalad7.mixinextras.injector.wrapoperation.WrapOperation;
import com.adm.events.EntityEvent;
import com.adm.events.PacketEvent;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.PacketListener;
import net.minecraft.network.protocol.Packet;
import net.minecraft.world.entity.Entity;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Shadow;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class ClientPacketListenerMixin {
    @Shadow private net.minecraft.client.multiplayer.ClientLevel level;
    @Unique private net.minecraft.client.multiplayer.ClientLevel adm$levelBeforeRespawn;

    // A respawn into another dimension is a new world (Hypixel transfers often are only that): same resets as a join.
    // RETURN, not TAIL (every exit after the menu is filled). The network-thread call never returns here: ensureRunningOnSameThread
    // throws it back to the client thread's queue, so this runs once, on the client thread, after the items are applied.
    @Inject(method = "handleContainerContent", at = @At("RETURN"))
    private void adm$contentApplied(net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket packet, CallbackInfo ci) {
        if (EventBus.hasListeners(com.adm.events.ContainerContentEvent.class) && net.minecraft.client.Minecraft.getInstance().isSameThread())
            new com.adm.events.ContainerContentEvent(packet.containerId(), packet.items()).postAndCatch();
    }

    @Inject(method = "handleRespawn", at = @At("HEAD"))
    private void adm$beforeRespawn(net.minecraft.network.protocol.game.ClientboundRespawnPacket packet, CallbackInfo ci) {
        if (net.minecraft.client.Minecraft.getInstance().isSameThread()) this.adm$levelBeforeRespawn = this.level;
    }

    @Inject(method = "handleRespawn", at = @At("RETURN"))
    private void adm$afterRespawn(net.minecraft.network.protocol.game.ClientboundRespawnPacket packet, CallbackInfo ci) {
        net.minecraft.client.multiplayer.ClientLevel before = this.adm$levelBeforeRespawn;
        this.adm$levelBeforeRespawn = null;
        if (before != null && this.level != before) com.adm.events.LevelEvent.Load.INSTANCE.postAndCatch();
    }

    @ModifyExpressionValue(method = "tick", at = @At(value = "INVOKE", target = "Lnet/minecraft/client/gui/components/DebugScreenOverlay;showNetworkCharts()Z"))
    private boolean alwaysSendPing(boolean original) {
        return original || com.adm.utils.PingDemand.wanted();
    }

    @WrapOperation(method = "handleBundlePacket", at = @At(value = "INVOKE", target = "Lnet/minecraft/network/protocol/Packet;handle(Lnet/minecraft/network/PacketListener;)V"))
    private void wrapPacketHandle(Packet<?> packet, PacketListener listener, Operation<Void> original) {
        if (com.adm.events.core.PostGuard.wantsPacket(PacketEvent.Receive.class, packet) && new PacketEvent.Receive(packet).postAndCatch()) return;
        original.call(packet, listener);
    }

    @WrapOperation(method = "handleEntityEvent", at = @At(value = "INVOKE", target = "Lnet/minecraft/world/entity/Entity;handleEntityEvent(B)V"))
    private void onHandleEntityEvent(Entity instance, byte id, Operation<Void> original) {
        if (EventBus.hasListeners(EntityEvent.Event.class)) new EntityEvent.Event(instance, id).postAndCatch();
        original.call(instance, id);
    }
}