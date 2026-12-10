package com.adm.features.impl.m4

import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.events.core.onSend
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.itemId
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.thorn.Thorn
import net.minecraft.network.protocol.game.ServerboundAttackPacket
import net.minecraft.network.protocol.game.ServerboundPunchPacket
import net.minecraft.network.protocol.game.ServerboundUseItemPacket
import net.minecraft.tags.ItemTags

object BlockOverkill : Module(
    name = "Block Overkill",
    category = Category.M4,
    description = "Stops your kills while a bear spawns or is alive: they would count for nothing. Off for the last bear: bear 6 on M4, 4 on F4, one later for each miss."
) {
    private val blockMelee by BooleanSetting("Block Melee", true, desc = "Cancels your hits on spirits. A mage's left click with a sword still beams, as a click on air.")
    private val blockWither by BooleanSetting("Block Wither Impact", true, desc = "Cancels Hyperion, Astraea, Scylla, Valkyrie and Necron's Blade right clicks.")

    private val WITHER_BLADES = setOf("HYPERION", "ASTRAEA", "SCYLLA", "VALKYRIE", "NECRON_BLADE")
    // ahead of every other send listener: Zpew would jump the camera for a click that never goes out
    private const val PRIORITY = 1000

    init {
        onSend<ServerboundAttackPacket>(priority = PRIORITY) {
            if (!blockMelee || !M4.active || !Thorn.voids || !M4.isSpirit(entityId)) return@onSend
            it.cancel()
            val p = mc.player ?: return@onSend
            if (M4.isClass(DungeonClass.MAGE) && p.mainHandItem.`is`(ItemTags.SWORDS)) mc.connection?.send(ServerboundPunchPacket())
        }

        onSend<ServerboundUseItemPacket>(priority = PRIORITY) {
            if (!blockWither || !M4.active || !Thorn.voids) return@onSend
            if (mc.player?.mainHandItem?.itemId in WITHER_BLADES) it.cancel()
        }
    }
}
