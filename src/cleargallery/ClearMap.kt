package com.engineerclient.cleargallery

import com.adm.features.impl.dungeon.map.fillRoom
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

class ClearMap(c: Clear) {
    private val named = HashMap<String, DungeonRoom>()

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
        }.also { if (r.name.isNotEmpty()) named[r.name] = it }
    }

    private val doors: List<DungeonDoor> = c.doors.mapNotNull { d ->
        val rot = enumOrNull<DoorRotation>(d.rotation) ?: return@mapNotNull null
        DungeonDoor(IVec2(d.x, d.z), rot, enumOrNull<DoorType>(d.type) ?: DoorType.Normal, Color(d.color))
    }

    fun draw(g: GuiGraphicsExtractor, x: Int, y: Int, size: Int) = drawHeat(g, x, y, size, emptyMap(), emptyList(), null)

    fun drawHeat(g: GuiGraphicsExtractor, x: Int, y: Int, size: Int, tints: Map<String, Int>, path: List<HeatPoint>, dwell: FloatArray?) {
        g.fill(x, y, x + size, y + size, 0x40000000)
        val pose = g.pose()
        pose.pushMatrix()
        pose.translate(x.toFloat(), y.toFloat())
        pose.scale(size / SIDE)
        pose.translate(5f, 5f)
        g.renderMap(rooms, doors, emptyList(), live = false)
        for ((name, color) in tints) named[name]?.let { g.fillRoom(it, color) }
        for (i in path.indices) {
            val p = path[i]
            pose.pushMatrix()
            pose.translate(mapUnit(p.x), mapUnit(p.z))
            g.fill(-1, -1, 1, 1, heatColor(dwell?.getOrNull(i) ?: 0f))
            pose.popMatrix()
        }
        pose.popMatrix()
    }

    fun roomAt(mx: Double, my: Double, x: Int, y: Int, size: Int): String? {
        val u = (mx - x) / (size / SIDE) - 5
        val v = (my - y) / (size / SIDE) - 5
        if (u < 0 || v < 0) return null
        val tile = IVec2((u / GRID).toInt(), (v / GRID).toInt())
        return named.entries.firstOrNull { (_, r) -> r.tiles.any { it.x == tile.x && it.z == tile.z } }?.key
    }

    fun centre(name: String, x: Int, y: Int, size: Int): Pair<Int, Int>? {
        val r = named[name] ?: return null
        if (r.tiles.isEmpty()) return null
        val cx = r.tiles.sumOf { it.x * GRID + GRID / 2.0 - 1 } / r.tiles.size
        val cz = r.tiles.sumOf { it.z * GRID + GRID / 2.0 - 1 } / r.tiles.size
        return (x + (cx + 5) * size / SIDE).toInt() to (y + (cz + 5) * size / SIDE).toInt()
    }

    private companion object {
        const val SIDE = 128f
        // MapRenderer's: 32 blocks per 20 units, world -200 at 0
        const val GRID = 20
        fun mapUnit(world: Double): Float = ((world + 200) * GRID / 32).toFloat()

        fun heatColor(t: Float): Int {
            val c = t.coerceIn(0f, 1f)
            val r: Int; val gr: Int; val b: Int
            if (c < 0.5f) { val k = c * 2; r = (60 + 195 * k).toInt(); gr = (140 + 80 * k).toInt(); b = (255 * (1 - k)).toInt() }
            else { val k = (c - 0.5f) * 2; r = 255; gr = (220 * (1 - k)).toInt(); b = 0 }
            return (0xFF shl 24) or (r shl 16) or (gr shl 8) or b
        }
        inline fun <reified E : Enum<E>> enumOrNull(name: String): E? = enumValues<E>().firstOrNull { it.name == name }
    }
}
