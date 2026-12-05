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

// Storm armor Witherborn: full set summons small wither that explodes on enemies (F7 boss: on boss). Client sees a wither like Maxor -> mistaken death/hit/aim target.
// Detect by first appearance: recorded F7/M7 Witherborns spawned within 4 blocks of a player, bosses never closer than ~5 (usually 15+). Boss re-entering view keeps id -> only an id's first sighting decides. Scaled-down wither (scale < 0.9) counts too.
object Witherborn {
    private const val NEAR = 4.5

    private val minions: MutableSet<Int> = ConcurrentHashMap.newKeySet()
    private val seen: MutableSet<Int> = ConcurrentHashMap.newKeySet()

    fun register() {
        // Network thread at spawn, before anything else hears of it.
        onReceive<ClientboundAddEntityPacket>(priority = Int.MAX_VALUE) {
            if (type == EntityTypes.WITHER) onSpawn(id, x, y, z)
        }
        on<LevelEvent.Load> { minions.clear(); seen.clear() }
        EventBus.subscribe(this)
    }

    @JvmStatic
    fun onSpawn(id: Int, x: Double, y: Double, z: Double): Boolean {
        if (id in seen) return id in minions
        // Game thread mutates player list meanwhile: copy may hold nulls/fail -> retried next time.
        val near = runCatching { EngineerClient.mc.level?.players()?.toList()?.any { it != null && it.distanceToSqr(x, y, z) <= NEAR * NEAR } }.getOrNull() ?: return false
        if (near) minions += id
        seen += id
        return near
    }

    @JvmStatic
    fun isMinion(e: Entity): Boolean = e.id in minions || (e is WitherBoss && e.scale < 0.9f)

    @JvmStatic
    fun isBoss(e: Entity?): Boolean = e is WitherBoss && !isMinion(e)

    // Sound within 2 blocks of a Witherborn wither.
    fun soundFromMinion(x: Double, y: Double, z: Double): Boolean {
        val level = EngineerClient.mc.level ?: return false
        return minions.any { id -> level.getEntity(id)?.let { it.distanceToSqr(x, y, z) <= 4.0 } == true }
    }
}
