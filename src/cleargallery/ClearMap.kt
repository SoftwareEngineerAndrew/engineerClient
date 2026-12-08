package com.engineerclient.cleargallery

import com.adm.features.impl.dungeon.map.renderMap
import com.adm.features.impl.dungeon.map.tile.*
import com.adm.utils.*
import net.minecraft.client.gui.GuiGraphicsExtractor

class ClearMap(c: Clear) {
    private val rooms: List<DungeonRoom> = c.rooms.mapNotNull { r ->
        val type = enumOrNull<RoomType>(r.type) ?: return@mapNotNull null
        val first = r.tiles.firstOrNull() ?: return@mapNotNull null
        DungeonRoom(type, IVec2(first[0], first[1]), r.core?.let(RoomData::getRoomData)).apply {
            r.tiles.forEach { addSegment(DungeonTile(IVec2(it[0], it[1]))) }
            enumOrNull<RoomShape>(r.shape)?.let { shape = it }
            rotation = enumOrNull<RoomRotation>(r.rotation)
            checkmark = enumOrNull<MapCheckmark>(r.checkmark) ?: MapCheckmark.NONE
            foundSecrets = r.found ?: if (checkmark == MapCheckmark.GREEN) data?.maxSecrets else null
            walkedInto = true; mapSeen = true
        }
    }
    private val doors: List<DungeonDoor> = c.doors.mapNotNull { d ->
        val rot = enumOrNull<DoorRotation>(d.rotation) ?: return@mapNotNull null
        DungeonDoor(IVec2(d.x, d.z), rot, enumOrNull<DoorType>(d.type) ?: DoorType.Normal, Color(d.color))
    }

    fun draw(g: GuiGraphicsExtractor, x: Int, y: Int, size: Int) {
        g.fill(x, y, x + size, y + size, 0x40000000)
        g.pose().apply { pushMatrix(); translate(x.toFloat(), y.toFloat()); scale(size / 128f); translate(5f, 5f); g.renderMap(rooms, doors, emptyList(), live = false); popMatrix() }
    }

    private companion object { inline fun <reified E : Enum<E>> enumOrNull(name: String): E? = enumValues<E>().firstOrNull { it.name == name } }
}
