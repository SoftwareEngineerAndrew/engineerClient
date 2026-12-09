package com.adm.features.impl.boss

import com.adm.AdmMod.mc
import com.adm.events.EntityEvent
import com.adm.utils.modMessage
import com.adm.utils.toFixed
import net.minecraft.world.entity.boss.enderdragon.EnderDragon
import net.minecraft.world.entity.decoration.ArmorStand
import net.minecraft.world.item.Items
import java.util.*

object DragonCheck {

    val dragonHealthMap = mutableMapOf<UUID, Pair<EnderDragon, Float>>()

    class Label(val dragon: EnderDragon, var text: String)

    // drawn health per dragon, from spawn until death; text made on each update
    val labels = HashMap<UUID, Label>()
    private val maxSeen = HashMap<UUID, Float>()

    fun clear() {
        dragonHealthMap.clear()
        labels.clear()
        maxSeen.clear()
    }

    // max health attribute when Hypixel sets it past vanilla's, else highest health seen
    private fun maxHealth(dragon: EnderDragon, hp: Float): Float {
        val seen = maxOf(maxSeen[dragon.uuid] ?: 0f, hp)
        maxSeen[dragon.uuid] = seen
        return dragon.maxHealth.takeIf { it > SYNCED_HP } ?: seen
    }

    // Above this synced health = real HP, sent every hit; 200 while spawning, 0 on death.
    const val SYNCED_HP = 1024f

    fun dragonUpdate(event: EntityEvent.SetData) {
        val entity = event.entity as? EnderDragon ?: return
        val values = event.synchedDataValues
        var hp = -1f
        for (i in values.indices) {
            val v = values[i]
            if (v.id == 9) { hp = v.value as? Float ?: return; break }
        }
        if (hp > SYNCED_HP || hp == 0f) DragonDamage.health(entity, hp)
        if (hp > SYNCED_HP) {
            dragonHealthMap[entity.uuid] = Pair(entity, hp)
            val text = healthText(hp, maxHealth(entity, hp))
            labels[entity.uuid]?.let { it.text = text } ?: labels.put(entity.uuid, Label(entity, text))
            return
        }
        if (hp != 0f) return
        if (dragonHealthMap.containsKey(entity.uuid)) dragonHealthMap[entity.uuid] = Pair(entity, 0f)
        labels.remove(entity.uuid)

        WitherDragonsEnum.entries.firstOrNull { it.entityUUID == entity.uuid }?.let {
            if (it.state != WitherDragonState.DEAD) it.setDead(true)
        }
    }

    fun dragonSpawn(event: EntityEvent.Add) {
        val dragon = event.entity as? EnderDragon ?: return
        val uuid = dragon.uuid
        for (d in WitherDragonsEnum.entries) if (d.entityUUID == uuid) return
        WitherDragonsEnum.entries.find { it.spawnsAt(dragon.x, dragon.y, dragon.z) }?.setAlive(uuid)
        // synced health reads 200 until first hit; a new dragon is full
        val max = dragon.maxHealth
        labels[uuid] = Label(dragon, if (max > SYNCED_HP) healthText(max, max) else FULL)
    }

    private const val FULL = "§aFull"

    fun healthText(health: Float, max: Float): String {
        val part = if (max > 0) health / max else 1f
        val colour = when {
            part >= 0.75f -> "§a"
            part >= 0.5f -> "§e"
            part >= 0.25f -> "§6"
            else -> "§c"
        }
        return when {
            health >= 1_000_000_000 -> "$colour${(health / 1_000_000_000).toFixed(1)}b"
            health >= 1_000_000 -> "$colour${(health / 1_000_000).toFixed(1)}m"
            health >= 1_000 -> "$colour${(health / 1_000).toFixed(1)}k"
            else -> "$colour${health.toInt()}"
        }
    }

    fun dragonSprayed(event: EntityEvent.SetItemSlot) {
        if (event.stack.item != Items.PACKED_ICE) return
        val sprayedEntity = event.entity as? ArmorStand ?: return

        WitherDragonsEnum.entries.forEach { dragon ->
            val entity = mc.level?.getEntity(dragon.entityUUID ?: return@forEach) as? EnderDragon ?: return@forEach
            if (dragon.isSprayed || dragon.state != WitherDragonState.ALIVE || sprayedEntity.distanceTo(entity) > 8) return@forEach

            if (WitherDragons.sendSpray) {
                modMessage("§${dragon.colorCode}${dragon.name} §fdragon was sprayed in §c${(WitherDragons.currentTick - dragon.spawnedTime).let { 
                    "$it §ftick${if (it > 1) "s" else ""}" 
                }}.")
            }
            dragon.isSprayed = true
        }
    }
}

