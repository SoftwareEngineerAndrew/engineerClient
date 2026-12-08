package com.engineerclient.secretping

import com.adm.events.*
import com.adm.events.core.*
import com.adm.utils.ServerUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient.mc
import com.engineerclient.early.Sent
import com.engineerclient.misc.ItemHighlight
import net.minecraft.client.particle.ItemPickupParticle
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket
import net.minecraft.sounds.*
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity

object EarlyPickup {
    private val taken = HashMap<Int, Long>()
    private val missed = HashSet<Int>()

    fun due(item: ItemEntity): Boolean {
        val player = mc.player ?: return false
        val halfMs = ServerUtils.averagePing / 2
        if (item.tickCount + halfMs / 50.0 < 5) return false
        val at = Sent.at(System.nanoTime() - halfMs * 1_000_000L) ?: player.position()
        return player.getDimensions(player.pose).makeBoundingBox(at).inflate(3.0, 1.5, 3.0).intersects(item.boundingBox)
    }

    @JvmStatic fun hides(entity: Entity): Boolean = entity.id in taken
    @JvmStatic fun takenAlready(packet: ClientboundTakeItemEntityPacket): Boolean {
        if (taken.remove(packet.itemId) == null || packet.playerId != mc.player?.id) return false
        mc.level?.removeEntity(packet.itemId, Entity.RemovalReason.DISCARDED); return true
    }

    fun install() {
        on<LevelEvent.Load> { taken.clear(); missed.clear() }
        on<TickEvent.End> {
            val level = mc.level ?: return@on; val player = mc.player ?: return@on
            val now = System.nanoTime(); val late = ServerUtils.averagePing * 1_000_000L + 250_000_000L
            taken.entries.removeIf { (id, at) ->
                val gone = level.getEntity(id)?.isRemoved != false
                if (!gone && now - at > late) missed += id
                gone || now - at > late
            }
            if (!DungeonUtils.inClear) return@on
            for (e in level.entitiesForRendering()) {
                if (e !is ItemEntity || e.isRemoved || e.id in taken || e.id in missed || !ItemHighlight.wanted(e) || !due(e)) continue
                taken[e.id] = now; val r = level.random
                level.playLocalSound(e.x, e.y, e.z, SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.2f, (r.nextFloat() - r.nextFloat()) * 1.4f + 2f, false)
                mc.particleEngine.add(ItemPickupParticle(level, mc.entityRenderDispatcher.extractEntity(e, 1f), player, e.deltaMovement))
            }
        }
        SubscribeWhile.add(this, { taken.clear(); missed.clear() }) { SecretPing.earlyPickupOn }
    }
}
