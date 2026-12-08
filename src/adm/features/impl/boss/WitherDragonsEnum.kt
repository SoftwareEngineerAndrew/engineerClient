package com.adm.features.impl.boss

import com.adm.features.impl.boss.WitherDragons.currentTick
import com.adm.AdmMod.mc
import com.adm.utils.Color
import com.adm.utils.Colors
import com.adm.utils.alert
import com.adm.utils.modMessage
import net.minecraft.core.BlockPos
import net.minecraft.core.particles.ParticleTypes
import net.minecraft.network.protocol.game.ClientboundLevelParticlesPacket
import net.minecraft.world.phys.AABB
import java.util.*
import kotlin.math.abs

enum class WitherDragonsEnum(
    val spawnPos: BlockPos,
    val statuePos: BlockPos,
    val lbStand: BlockPos,
    val aabbDimensions: AABB,
    val colorCode: Char,
    val color: Color,
    val xRange: ClosedFloatingPointRange<Double>,
    val zRange: ClosedFloatingPointRange<Double>,
    var timeToSpawn: Int = 100,
    var state: WitherDragonState = WitherDragonState.DEAD,
    var timesSpawned: Int = 0,
    var entityUUID: UUID? = null,
    var isSprayed: Boolean = false,
    var spawnedTime: Long = 0
) {
    Red(BlockPos(27, 14, 59), BlockPos(32, 22, 59), BlockPos(27, 0, 56), AABB(14.5, 13.0, 45.5, 39.5, 28.0, 70.5), 'c', Colors.MINECRAFT_RED, 24.0..30.0, 56.0..62.0),
    Orange(BlockPos(85, 14, 56), BlockPos(80, 23, 56), BlockPos(82, 0, 56), AABB(72.0, 8.0, 47.0, 102.0, 28.0, 77.0), '6', Colors.MINECRAFT_GOLD, 82.0..88.0, 53.0..59.0),
    Green(BlockPos(27, 14, 94), BlockPos(32, 23, 94), BlockPos(27, 0, 92), AABB(7.0, 8.0, 80.0, 37.0, 28.0, 110.0), 'a', Colors.MINECRAFT_GREEN, 23.0..29.0, 91.0..97.0),
    Blue(BlockPos(84, 14, 94), BlockPos(79, 23, 94), BlockPos(82, 0, 96), AABB(71.5, 13.0, 82.5, 96.5, 26.0, 107.5), 'b', Colors.MINECRAFT_AQUA, 82.0..88.0, 91.0..97.0),
    Purple(BlockPos(56, 14, 125), BlockPos(56, 22, 120), BlockPos(56, 0, 124), AABB(45.5, 13.0, 113.5, 68.5, 23.0, 136.5), '5', Colors.MINECRAFT_DARK_PURPLE, 53.0..59.0, 122.0..128.0);

    var arrowHits = 0

    // Real spawns appear on spawn column (Purple: rising); dragon flying back into range can sit in another's box.
    fun spawnsAt(x: Double, y: Double, z: Double): Boolean =
        abs(x - spawnPos.x) <= 1.5 && abs(z - spawnPos.z) <= 1.5 && y >= spawnPos.y - 1 && y <= spawnPos.y + 16

    fun setAlive(entityUUID: UUID?) {
        if (entityUUID != null) this.entityUUID = entityUUID

        if (state != WitherDragonState.SPAWNING) return
        state = WitherDragonState.ALIVE

        timesSpawned++
        spawnedTime = currentTick
        isSprayed = false
        arrowHits = 0
        DragonArrowHits.spawned(this)

        if (WitherDragons.enabled && WitherDragons.sendSpawned)
            modMessage("§${colorCode}${name} §fdragon spawned §8(§7${timesSpawned}§8)")
    }

    fun setDead(realTime: Boolean) {
        state = WitherDragonState.DEAD
        entityUUID = null

        WitherDragons.spawnOrder.remove(this)

        if (WitherDragons.enabled && WitherDragons.sendTime &&  realTime)
            WitherDragons.dragonPBs.time(name, (currentTick - spawnedTime) / 20f, "s§7!", "§${colorCode}${name} §7was alive for §6")
        if (WitherDragons.enabled && WitherDragons.arrowHits && realTime)
            modMessage("§${colorCode}${name} §7took §e$arrowHits §7of your arrows.")
        if (WitherDragons.enabled && WitherDragons.partyArrowHits && realTime) DragonArrowHits.report(this)
    }

    companion object {
        fun reset(soft: Boolean = false) {
            if (soft) {
                WitherDragonsEnum.entries.forEach {
                    it.state = WitherDragonState.DEAD
                    it.timesSpawned++
                }
                WitherDragons.spawnOrder.clear()
                return
            }

            WitherDragonsEnum.entries.forEach {
                it.timeToSpawn = 0
                it.timesSpawned = 0
                it.state = WitherDragonState.DEAD
                it.entityUUID = null
                it.isSprayed = false
                it.spawnedTime = 0
            }
            WitherDragons.spawnOrder.clear()
        }
    }
}

enum class WitherDragonState {
    SPAWNING,
    ALIVE,
    DEAD
}

fun handleSpawnPacket(particle: ClientboundLevelParticlesPacket) {
    if (
        particle.count != 20 ||
        (particle.y != 19.0 && particle.y != HIGH_Y) ||
        particle.particle.type != ParticleTypes.FLAME ||
        particle.xDist != 2f ||
        particle.yDist != 3f ||
        particle.zDist != 2f ||
        particle.xMaxSpeed != 0f ||
        particle.yMaxSpeed != 0f ||
        particle.zMaxSpeed != 0f ||
        particle.x % 1 != 0.0 ||
        particle.z % 1 != 0.0
    ) return

    if (WitherDragons.runOver) return
    val dragon = WitherDragonsEnum.entries.find {
        it.state != WitherDragonState.SPAWNING && particle.x in it.xRange && particle.z in it.zRange
    } ?: return

    // Dragon dying out of render distance sends no death; its next flames = gone.
    if (dragon.state == WitherDragonState.ALIVE) dragon.setDead(false)
    dragon.state = WitherDragonState.SPAWNING
    dragon.timeToSpawn = 100
    WitherDragons.spawnOrder.add(dragon)

    if (!WitherDragons.enabled || !WitherDragons.dragonTitle) return
    val high = if (particle.y == HIGH_Y) " §lHIGH" else ""
    val mine = WitherDragons.myDragon()
    val second = mine != null && WitherDragons.split && WitherDragons.spawnOrder.count { it.state == WitherDragonState.SPAWNING } > 1
    val title = if (second) "§${mine!!.colorCode}${mine.name} is yours!$high" else "§${dragon.colorCode}${dragon.name} is spawning!$high"
    mc.execute { alert(title, true) }
}

// Some spawns 8 blocks higher (dragon y 22), flames too.
private const val HIGH_Y = 27.0

