package com.engineerclient.mixin;

import adm.ec.events.EntityEvent;
import adm.ec.events.EventDispatcher;
import adm.ec.events.SecretPickupEvent;
import adm.ec.events.core.EventBus;
import adm.ec.events.core.PostGuard;
import adm.ec.skyblock.DungeonUtils;
import com.mojang.datafixers.util.Pair;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.game.ClientboundMoveEntityPacket;
import net.minecraft.network.protocol.game.ClientboundRemoveEntitiesPacket;
import net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket;
import net.minecraft.network.protocol.game.ClientboundSetEquipmentPacket;
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket;
import net.minecraft.network.protocol.game.ClientboundTeleportEntityPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;

@Mixin(ClientPacketListener.class)
public class EntityPacketMixin {
    @Inject(method = "handleSetEntityData", at = @At("TAIL"))
    private void ec$onEntityData(ClientboundSetEntityDataPacket packet, CallbackInfo ci) {
        if (!PostGuard.wants(EntityEvent.SetData.class)) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Entity entity = level.getEntity(packet.id());
        if (entity != null) {
            EventBus.INSTANCE.postAndCatch(new EntityEvent.SetData(entity, packet.packedItems()));
        }
    }

    @Inject(method = "handleSetEquipment", at = @At("TAIL"))
    private void ec$onEntityEquipment(ClientboundSetEquipmentPacket packet, CallbackInfo ci) {
        if (!PostGuard.wants(EntityEvent.SetItemSlot.class)) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Entity entity = level.getEntity(packet.getEntity());
        if (entity == null) return;
        for (Pair<EquipmentSlot, ItemStack> pair : packet.getSlots()) {
            EventBus.INSTANCE.postAndCatch(new EntityEvent.SetItemSlot(entity, pair.getFirst(), pair.getSecond()));
        }
    }

    @Inject(method = "handleMoveEntity", at = @At("TAIL"))
    private void ec$onEntityMove(ClientboundMoveEntityPacket packet, CallbackInfo ci) {
        if (!PostGuard.wants(EntityEvent.Move.class)) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Entity entity = packet.getEntity(level);
        if (entity != null) {
            EventBus.INSTANCE.postAndCatch(new EntityEvent.Move(entity, entity.position()));
        }
    }

    @Inject(method = "handleTeleportEntity", at = @At("TAIL"))
    private void ec$onEntityTeleport(ClientboundTeleportEntityPacket packet, CallbackInfo ci) {
        if (!PostGuard.wants(EntityEvent.Move.class)) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Entity entity = level.getEntity(packet.id());
        if (entity != null) {
            EventBus.INSTANCE.postAndCatch(new EntityEvent.Move(entity, entity.position()));
        }
    }

    @Inject(method = "handleTakeItemEntity", at = @At("HEAD"))
    private void ec$onTakeItem(ClientboundTakeItemEntityPacket packet, CallbackInfo ci) {
        if (!DungeonUtils.INSTANCE.getInDungeons() || !PostGuard.wants(SecretPickupEvent.Item.class)) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        Entity entity = level.getEntity(packet.getItemId());
        if (entity instanceof ItemEntity itemEntity) {
            EventDispatcher.INSTANCE.onSecretItemEntityRemoved(itemEntity);
        }
    }

    @Inject(method = "handleRemoveEntities", at = @At("HEAD"))
    private void ec$onRemoveEntities(ClientboundRemoveEntitiesPacket packet, CallbackInfo ci) {
        if (!DungeonUtils.INSTANCE.getInDungeons() || !PostGuard.wants(SecretPickupEvent.Bat.class)) return;
        ClientLevel level = Minecraft.getInstance().level;
        if (level == null) return;
        for (int id : packet.entityIds()) {
            Entity entity = level.getEntity(id);
            if (entity != null) {
                EventDispatcher.INSTANCE.onSecretBatEntityRemoved(entity);
            }
        }
    }
}
