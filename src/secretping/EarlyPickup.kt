package com.engineerclient.secretping

import com.adm.events.LevelEvent
import com.adm.events.TickEvent
import com.adm.events.core.SubscribeWhile
import com.adm.events.core.on
import com.adm.utils.ServerUtils
import com.adm.utils.skyblock.dungeon.DungeonUtils
import com.engineerclient.EngineerClient.mc
import com.engineerclient.early.Sent
import com.engineerclient.misc.ItemHighlight
import net.minecraft.client.particle.ItemPickupParticle
import net.minecraft.network.protocol.game.ClientboundTakeItemEntityPacket
import net.minecraft.sounds.SoundEvents
import net.minecraft.sounds.SoundSource
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.item.ItemEntity

// Secret items fly to you when Hypixel takes them, not a ping later when it says so.
object EarlyPickup {
    // Pickable 5t after spawn (since Minister update; alldata outdated).
    private const val PICKUP_DELAY = 5
    // Hypixel pickup box = player box grown 3, 1.5, 3.
    private const val GROW_XZ = 3.0
    private const val GROW_Y = 1.5
    // Beyond RTT: how long an item stays hidden without Hypixel taking it before reshown.
    private const val SLACK_NS = 250_000_000L

    private val taken = HashMap<Int, Long>()
    private val missed = HashSet<Int>()

    // Hypixel has it taken by you now: old enough there + inside box around where it has you (~ping/2 ago).
    fun due(item: ItemEntity): Boolean {
        val player = mc.player ?: return false
        val halfMs = ServerUtils.averagePing / 2
        if (item.tickCount + halfMs / 50.0 < PICKUP_DELAY) return false
        val at = Sent.at(System.nanoTime() - halfMs * 1_000_000L) ?: player.position()
        return player.getDimensions(player.pose).makeBoundingBox(at).inflate(GROW_XZ, GROW_Y, GROW_XZ).intersects(item.boundingBox)
    }

    // isEmpty first: `id in taken` boxes the id (Integer above 127) and this runs for entities every frame
    @JvmStatic
    fun hides(entity: Entity): Boolean = taken.isNotEmpty() && entity.id in taken

    @JvmStatic
    fun hasTaken(): Boolean = taken.isNotEmpty()

    @JvmStatic
    // Hypixel's take of one already shown: item just goes.
    fun takenAlready(packet: ClientboundTakeItemEntityPacket): Boolean {
        if (taken.remove(packet.itemId) == null) return false
        if (packet.playerId != mc.player?.id) return false
        mc.level?.removeEntity(packet.itemId, Entity.RemovalReason.DISCARDED)
        return true
    }

    fun install() {
        on<LevelEvent.Load> { taken.clear(); missed.clear() }
        on<TickEvent.End> {
            val level = mc.level ?: return@on
            val player = mc.player ?: return@on
            val now = System.nanoTime()
            val late = ServerUtils.averagePing * 1_000_000L + SLACK_NS
            taken.entries.removeIf { (id, at) ->
                val gone = level.getEntity(id)?.isRemoved != false
                if (!gone && now - at > late) missed += id
                gone || now - at > late
            }
            if (!DungeonUtils.inClear) return@on
            com.engineerclient.performance.EntityIndex.forEachItem(level) { e ->
                if (e.isRemoved || e.id in taken || e.id in missed || !ItemHighlight.wanted(e) || !due(e)) return@forEachItem
                taken[e.id] = now
                val r = level.random
                level.playLocalSound(e.x, e.y, e.z, SoundEvents.ITEM_PICKUP, SoundSource.PLAYERS, 0.2f, (r.nextFloat() - r.nextFloat()) * 1.4f + 2f, false)
                mc.particleEngine.add(ItemPickupParticle(level, mc.entityRenderDispatcher.extractEntity(e, 1f), player, e.deltaMovement))
            }
        }
        SubscribeWhile.add(this, { taken.clear(); missed.clear() }) { SecretPing.earlyPickupOn }
    }
}
