package com.engineerclient.cleargallery

import com.adm.features.impl.dungeon.map.renderMap
import com.adm.features.impl.dungeon.map.tile.DoorRotation
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.DungeonTile
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomData
import com.adm.features.impl.dungeon.map.tile.RoomRotation
import com.adm.features.impl.dungeon.map.tile.RoomShape
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Color
import com.adm.utils.IVec2
import net.minecraft.client.gui.GuiGraphicsExtractor

/** A saved clear as the Dungeon Map draws it, its rooms and doors built once. */
class ClearMap(c: Clear) {
    private val rooms: List<DungeonRoom> = c.rooms.mapNotNull { r ->
        val type = enumOrNull<RoomType>(r.type) ?: return@mapNotNull null
        val first = r.tiles.firstOrNull() ?: return@mapNotNull null
        DungeonRoom(type, IVec2(first[0], first[1]), r.core?.let(RoomData::getRoomData)).apply {
            for (t in r.tiles) addSegment(DungeonTile(IVec2(t[0], t[1])))
            enumOrNull<RoomShape>(r.shape)?.let { shape = it }
            rotation = enumOrNull<RoomRotation>(r.rotation)
            checkmark = enumOrNull<MapCheckmark>(r.checkmark) ?: MapCheckmark.NONE
            foundSecrets = r.found ?: if (checkmark == MapCheckmark.GREEN) data?.maxSecrets else null
            walkedInto = true
            mapSeen = true
        }
    }

    private val doors: List<DungeonDoor> = c.doors.mapNotNull { d ->
        val rot = enumOrNull<DoorRotation>(d.rotation) ?: return@mapNotNull null
        DungeonDoor(IVec2(d.x, d.z), rot, enumOrNull<DoorType>(d.type) ?: DoorType.Normal, Color(d.color))
    }

    fun draw(g: GuiGraphicsExtractor, x: Int, y: Int, size: Int) {
        g.fill(x, y, x + size, y + size, 0x40000000)
        val pose = g.pose()
        pose.pushMatrix()
        pose.translate(x.toFloat(), y.toFloat())
        pose.scale(size / SIDE)
        pose.translate(5f, 5f)
        g.renderMap(rooms, doors, emptyList(), live = false)
        pose.popMatrix()
    }

    private companion object {
        const val SIDE = 128f
        inline fun <reified E : Enum<E>> enumOrNull(name: String): E? = enumValues<E>().firstOrNull { it.name == name }
    }
}
