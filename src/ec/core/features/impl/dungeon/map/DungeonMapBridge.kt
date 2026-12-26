@file:Suppress("unused", "UNUSED_PARAMETER")

package adm.ec.features.impl.dungeon.map

import adm.ec.features.Module
import adm.ec.settings.Setting
import adm.ec.skyblock.DungeonDoor
import adm.ec.skyblock.DungeonRoom
import net.minecraft.client.gui.GuiGraphicsExtractor

typealias DungeonScan = adm.ec.skyblock.DungeonScan

object DungeonMap {
    enum class RoomTextOption { NONE, NAME, SECRETS, BOTH }

    val enabled: Boolean get() = adm.ec.features.map.DungeonMap.enabled
    val settings: MutableList<Setting<*>> get() = adm.ec.features.map.DungeonMap.settings
    @JvmField var syncSocket: Boolean = false
    @JvmField var mimicRoomColor: adm.ec.utils.Color = adm.ec.utils.Colors.RED
    fun registerSetting(name: String, setting: Setting<*>): Setting<*> =
        adm.ec.features.map.DungeonMap.registerSetting(setting)
    fun <S : Setting<*>> registerSetting(setting: S): S =
        adm.ec.features.map.DungeonMap.registerSetting(setting)
}

object DoorGraph {
    @JvmStatic fun reset() {}
}

class SpecialColumn(val name: String = "")

fun buildExampleRooms(): List<DungeonRoom> = emptyList()
fun buildExampleDoors(): List<DungeonDoor> = emptyList()
fun renderMap(graphics: GuiGraphicsExtractor) {}
fun fillRoom(graphics: GuiGraphicsExtractor, room: DungeonRoom) {}
fun renderPlayers(graphics: GuiGraphicsExtractor) {}
fun selfArrow(graphics: GuiGraphicsExtractor) {}
