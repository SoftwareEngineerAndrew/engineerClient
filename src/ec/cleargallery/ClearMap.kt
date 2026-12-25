package com.engineerclient.cleargallery

import adm.ec.features.impl.dungeon.map.fillRoom
import adm.ec.features.impl.dungeon.map.renderMap
import adm.ec.skyblock.DoorRotation
import adm.ec.skyblock.DoorType
import adm.ec.skyblock.DungeonDoor
import adm.ec.skyblock.DungeonRoom
import adm.ec.skyblock.DungeonTile
import adm.ec.skyblock.MapCheckmark
import adm.ec.skyblock.RoomData
import adm.ec.skyblock.RoomRotation
import adm.ec.skyblock.RoomShape
import adm.ec.skyblock.RoomType
import adm.ec.utils.Color
import adm.ec.utils.IVec2
import net.minecraft.client.gui.GuiGraphicsExtractor

class ClearMap(c: Clear) {
    private val named = HashMap<String, DungeonRoom>()

    private val rooms: List<DungeonRoom> = c.rooms.mapNotNull { r ->
        val type = enumOrNull<RoomType>(r.type) ?: return@mapNotNull null
        if (r.tiles.isEmpty()) return@mapNotNull null
        val shape = enumOrNull<RoomShape>(r.shape) ?: RoomShape.UNKNOWN
        val rot = enumOrNull<RoomRotation>(r.rotation) ?: RoomRotation.UNKNOWN
        val mark = enumOrNull<MapCheckmark>(r.checkmark) ?: MapCheckmark.NONE
        val data = RoomData(r.name, type, r.found ?: 0, shape = shape, cores = listOfNotNull(r.core))
        val components = r.tiles.mapTo(ArrayList(r.tiles.size)) { IVec2(it[0], it[1]) }
        DungeonRoom(r.name, data, rot, mark, components, isExplored = true).apply {
            foundSecrets = r.found ?: if (checkmark == MapCheckmark.GREEN) data.maxSecrets else 0
            walkedInto = true
        }.also { if (r.name.isNotEmpty()) named[r.name] = it }
    }

    private val doors: List<DungeonDoor> = c.doors.mapNotNull { d ->
        val rot = enumOrNull<DoorRotation>(d.rotation) ?: return@mapNotNull null
        DungeonDoor(d.x, d.z, enumOrNull<DoorType>(d.type) ?: DoorType.NORMAL, rot)
    }

    fun draw(g: GuiGraphicsExtractor, x: Int, y: Int, size: Int) = drawHeat(g, x, y, size, emptyMap(), emptyList(), null)

    fun drawHeat(g: GuiGraphicsExtractor, x: Int, y: Int, size: Int, tints: Map<String, Int>, path: List<HeatPoint>, dwell: FloatArray?) {
        g.fill(x, y, x + size, y + size, 0x40000000)
        val pose = g.pose()
        pose.pushMatrix()
        pose.translate(x.toFloat(), y.toFloat())
        pose.scale(size / SIDE)
        pose.translate(5f, 5f)
        for (r in rooms) fillRoomTiles(g, r, roomColor(r.type))
        for (d in doors) {
            val x = d.x * GRID
            val z = d.z * GRID
            if (d.rotation == DoorRotation.HORIZONTAL) g.fill(x + ROOM, z + 4, x + GRID, z + 12, d.color.rgba)
            else g.fill(x + 4, z + ROOM, x + 12, z + GRID, d.color.rgba)
        }
        for ((name, color) in tints) named[name]?.let { fillRoomTiles(g, it, color) }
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
        const val ROOM = 16
        fun mapUnit(world: Double): Float = ((world + 200) * GRID / 32).toFloat()

        fun roomColor(type: RoomType): Int = when (type) {
            RoomType.BLOOD -> 0xFFFF0000.toInt()
            RoomType.PUZZLE -> 0xFFB24CD8.toInt()
            RoomType.CHAMPION -> 0xFFE5E533.toInt()
            RoomType.TRAP -> 0xFFD87F33.toInt()
            RoomType.ENTRANCE -> 0xFF00AA00.toInt()
            RoomType.FAIRY -> 0xFFF27FA5.toInt()
            RoomType.RARE -> 0xFFBF6E2A.toInt()
            RoomType.NORMAL -> 0xFF6B3E26.toInt()
            else -> 0xFF404040.toInt()
        }

        fun fillRoomTiles(g: GuiGraphicsExtractor, r: DungeonRoom, color: Int) {
            val tiles = r.tiles
            for (t in tiles) {
                val x = t.x * GRID
                val z = t.z * GRID
                g.fill(x, z, x + ROOM, z + ROOM, color)
                val right = tiles.any { it.x == t.x + 1 && it.z == t.z }
                val down = tiles.any { it.x == t.x && it.z == t.z + 1 }
                if (right) g.fill(x + ROOM, z, x + GRID, z + ROOM, color)
                if (down) g.fill(x, z + ROOM, x + ROOM, z + GRID, color)
                if (right && down && tiles.any { it.x == t.x + 1 && it.z == t.z + 1 }) g.fill(x + ROOM, z + ROOM, x + GRID, z + GRID, color)
            }
        }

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
