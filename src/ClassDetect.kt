package com.engineerclient

import com.adm.events.core.EventBus
import com.adm.events.core.onReceive
import com.adm.utils.lore
import com.adm.utils.noControlCodes
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.network.protocol.game.ClientboundContainerSetContentPacket
import net.minecraft.network.protocol.game.ClientboundContainerSetSlotPacket
import net.minecraft.world.item.ItemStack

// Own class: tab in dungeons, else Mort's "Dungeon Classes" item lore (also after a swap outside a run); stashed in EcConfig.
object ClassDetect {

    var detected: DungeonClass? = null
        private set

    fun register() {
        onReceive<ClientboundContainerSetContentPacket> {
            if (containerId() == 0) return@onReceive
            val clazz = items().firstNotNullOfOrNull(::selectedIn) ?: return@onReceive
            EngineerClient.mc.execute { set(clazz, "menu") }
        }
        onReceive<ClientboundContainerSetSlotPacket> {
            if (containerId == 0) return@onReceive
            val clazz = selectedIn(item) ?: return@onReceive
            EngineerClient.mc.execute { set(clazz, "menu") }
        }
        EventBus.subscribe(this)
    }

    private fun selectedIn(stack: ItemStack): DungeonClass? {
        if (stack.isEmpty) return null
        for (line in stack.lore) {
            val name = line.string.noControlCodes.substringAfter("Currently Selected: ", "")
            if (name.isEmpty()) continue
            return DungeonClass.entries.firstOrNull { it != DungeonClass.EMPTY && it.name.equals(name.trim(), true) }
        }
        return null
    }

    fun reset() {
        detected = null
    }

    fun poll() {
        if (!DungeonUtils.inDungeons) return
        val clazz = DungeonUtils.currentDungeonPlayer.clazz
        if (clazz != DungeonClass.EMPTY) set(clazz, "tab")
    }

    private fun set(clazz: DungeonClass, from: String) {
        if (clazz == detected) return
        detected = clazz
        EngineerClient.logger.info("[ec] own class from $from: ${clazz.name}")
        if (EcConfig.data.lastKnownClass != clazz.name) {
            EcConfig.data.lastKnownClass = clazz.name
            EcConfig.save()
        }
    }

    fun myClass(): DungeonClass? =
        detected ?: EcConfig.data.lastKnownClass?.let { stash ->
            DungeonClass.entries.firstOrNull { it != DungeonClass.EMPTY && (it.name == stash || stashName(it) == stash) }
        }

    // Old configs stored title-case ("Berserker").
    private fun stashName(clazz: DungeonClass): String =
        if (clazz == DungeonClass.BERSERK) "Berserker" else clazz.name.lowercase().replaceFirstChar(Char::titlecase)
}
