package com.engineerclient.misc

import com.engineerclient.EngineerClient
import com.adm.events.LevelEvent
import com.adm.events.core.EventBus
import com.adm.events.core.on
import com.adm.events.core.onReceive
import net.minecraft.network.protocol.game.ClientboundAddEntityPacket
import net.minecraft.world.entity.Entity
import net.minecraft.world.entity.EntityTypes
import net.minecraft.world.entity.boss.wither.WitherBoss
import java.util.concurrent.ConcurrentHashMap

// Storm armor's Witherborn wither looks like Maxor to the client. In recorded F7/M7 runs it always first appeared
// within 4 blocks of a player and bosses never closer than ~5, so an id's first sighting decides (a boss coming back
// into view keeps its id). A scaled-down wither counts too.
object Witherborn {
    private const val NEAR = 4.5

    private val minions: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val seen: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    fun register() {
        // Network thread: decided as the spawn arrives, before anything else hears of the wither.
        onReceive<ClientboundAddEntityPacket>(priority = Int.MAX_VALUE) {
            if (type == EntityTypes.WITHER) onSpawn(id, x, y, z)
        }
        on<LevelEvent.Load> { minions.clear(); seen.clear() }
        EventBus.subscribe(this)
    }

    @JvmStatic
    fun onSpawn(id: Int, x: Double, y: Double, z: Double): Boolean {
        if (id in seen) return id in minions
        // The game thread changes the player list meanwhile: a copy caught mid-change can hold nulls or fail, and is tried again next time.
        val near = runCatching { EngineerClient.mc.level?.players()?.toList()?.any { it != null && it.distanceToSqr(x, y, z) <= NEAR * NEAR } }.getOrNull() ?: return false
        if (near) minions += id
        seen += id
        return near
    }

    @JvmStatic
    fun isMinion(e: Entity): Boolean = e.id in minions || (e is WitherBoss && e.scale < 0.9f)

    @JvmStatic
    fun isBoss(e: Entity?): Boolean = e is WitherBoss && !isMinion(e)

    fun soundFromMinion(x: Double, y: Double, z: Double): Boolean {
        val level = EngineerClient.mc.level ?: return false
        return minions.any { id -> level.getEntity(id)?.let { it.distanceToSqr(x, y, z) <= 4.0 } == true }
    }
}
