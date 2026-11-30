package com.adm.features.impl.dungeon.map

import com.adm.AdmMod.mc
import com.adm.events.CheckmarkUpdateEvent
import com.adm.events.LevelEvent
import com.adm.events.MapUpdateEvent
import com.adm.events.core.on
import com.adm.events.core.onReceive
import com.adm.features.impl.dungeon.map.tile.DoorRotation
import com.adm.features.impl.dungeon.map.tile.DoorType
import com.adm.features.impl.dungeon.map.tile.DungeonDoor
import com.adm.features.impl.dungeon.map.tile.DungeonRoom
import com.adm.features.impl.dungeon.map.tile.MapCheckmark
import com.adm.features.impl.dungeon.map.tile.RoomType
import com.adm.utils.Colors
import com.adm.utils.IVec2
import com.adm.utils.skyblock.dungeon.DungeonUtils
import net.minecraft.network.protocol.game.ClientboundMapItemDataPacket
import net.minecraft.world.level.saveddata.maps.MapDecoration
import net.minecraft.world.level.saveddata.maps.MapDecorationType
import net.minecraft.world.level.saveddata.maps.MapDecorationTypes

object MapScan {

    private const val SIDE = 128
    private const val BLANK: Byte = 0
    private const val ENTRANCE: Byte = 30
    // In marker units (half a map pixel): more than a walk between map updates, under half a room.
    private const val MATCH_RANGE = 24

    @Volatile
    private var located = false

    /** The dungeon map's last pixels, for drawing Hypixel's own check marks. */
    @Volatile
    var pixels: ByteArray? = null
        private set

    init {
        on<LevelEvent.Load> { located = false; pixels = null }

        // Read on the client thread so the map and the rooms are never seen half updated.
        onReceive<ClientboundMapItemDataPacket> {
            if (!DungeonUtils.inClear || mapId().id and 1000 != 0) return@onReceive
            val marks = decorations().orElse(null)
            val patch = colorPatch().orElse(null)?.mapColors()
            val pixels = if (patch != null && patch.size >= SIDE * SIDE && patch[0] == BLANK) patch.copyOf() else null
            if (marks == null && pixels == null) return@onReceive
            mc.execute { update(marks, pixels) }
        }
    }

    private fun update(marks: List<MapDecoration>?, pixels: ByteArray?) {
        if (!DungeonUtils.inClear) return
        if (marks != null) placeTeammates(marks)
        if (pixels == null) return
        if (!located && !locate(pixels)) return
        if (DungeonScan.roomSize == -1) return
        read(pixels)
        MapScan.pixels = pixels
        MapUpdateEvent.postAndCatch()
    }

    private fun locate(pixels: ByteArray): Boolean {
        var i = 0
        while (i < pixels.size) {
            if (pixels[i] != ENTRANCE) { i++; continue }
            var end = i
            while (end < pixels.size && pixels[end] == ENTRANCE) end++
            val run = end - i
            // any start inside the run counts, so a long run is read from the start that leaves 18 (or 16) after it
            val size = if (run >= 18) 18 else if (run >= 16) 16 else 0
            if (size != 0) {
                val start = end - size
                DungeonScan.roomSize = size
                val gap = DungeonScan.roomGap
                DungeonScan.startX = ((start % SIDE) % gap).let { if (it == 0) 22 else it }
                DungeonScan.startY = ((start / SIDE) % gap).let { if (it == 0) 22 else it }
                located = true
                if (DungeonScan.startX == 5 && DungeonUtils.isFloor(4, 5, 6)) SpecialColumn.column = 5
                return true
            }
            i = end
        }
        return false
    }

    private fun placeTeammates(marks: List<MapDecoration>) {
        val frame = MapDecorationTypes.FRAME.value()
        // Markers come in teammate order, so a count that doesn't match would put names on the wrong heads.
        if (marks.count { it.type.value() != frame } != DungeonUtils.dungeonTeammatesNoSelf.count { !it.isDead }) return placeNearest(marks, frame)
        val mates = DungeonUtils.dungeonTeammatesNoSelf.iterator()
        for (mark in marks) {
            if (mark.type.value() == frame) continue
            while (mates.hasNext()) {
                val mate = mates.next()
                if (mate.isDead) continue
                mate.mapPos = IVec2(mark.x.toInt(), mark.y.toInt())
                mate.yaw = mark.rot() * 360 / 16f
                break
            }
        }
    }

    /** Each living teammate takes the marker nearest where theirs last was, closest pairs first; one with none near stays put. */
    private fun placeNearest(marks: List<MapDecoration>, frame: MapDecorationType) {
        val free = marks.filterTo(ArrayList()) { it.type.value() != frame }
        val mates = DungeonUtils.dungeonTeammatesNoSelf.filterTo(ArrayList()) { !it.isDead }
        while (free.isNotEmpty() && mates.isNotEmpty()) {
            var best = Int.MAX_VALUE
            var bestMate = 0
            var bestMark = 0
            for (i in mates.indices) for (j in free.indices) {
                val dx = mates[i].mapPos.x - free[j].x.toInt()
                val dz = mates[i].mapPos.z - free[j].y.toInt()
                val d = dx * dx + dz * dz
                if (d < best) { best = d; bestMate = i; bestMark = j }
            }
            if (best > MATCH_RANGE * MATCH_RANGE) return
            val mark = free.removeAt(bestMark)
            val mate = mates.removeAt(bestMate)
            mate.mapPos = IVec2(mark.x.toInt(), mark.y.toInt())
            mate.yaw = mark.rot() * 360 / 16f
        }
    }

    private fun read(pixels: ByteArray) {
        val gap = DungeonScan.roomGap
        val half = DungeonScan.roomSize / 2
        val link = DungeonScan.connectionGap
        val ox = DungeonScan.startX
        val oz = DungeonScan.startY

        val types = arrayOfNulls<RoomType>(36)
        val corners = ByteArray(36)
        val centres = ByteArray(36)

        for (t in 0 until 36) {
            val col = t % 6
            val row = t / 6
            val x = ox + col * gap
            val z = oz + row * gap

            val corner = pixel(pixels, x, z)
            if (corner != BLANK) {
                val type = RoomType.fromMapColor(corner)
                if (type != null && type != RoomType.UNKNOWN && type != RoomType.UNDISCOVERED) {
                    types[t] = type
                    corners[t] = corner
                    centres[t] = pixel(pixels, x + half, z + half)
                }
            }

            if (col < 5) {
                val door = pixel(pixels, x + link, z + half)
                if (door != BLANK && pixel(pixels, x + link, z + half - 4) == BLANK) markDoor(col, row, DoorRotation.Horizontal, DoorType.fromColor(door))
            }
            if (row < 5) {
                val door = pixel(pixels, x + half, z + link)
                if (door != BLANK && pixel(pixels, x + half - 4, z + link) == BLANK) markDoor(col, row, DoorRotation.Vertical, DoorType.fromColor(door))
            }
        }

        dropMissingDoors(pixels, types)

        val seen = BooleanArray(36)
        val group = IntArray(36)
        for (t in 0 until 36) {
            val type = types[t] ?: continue
            if (seen[t]) continue
            seen[t] = true
            group[0] = t
            var head = 0
            var size = 1
            while (head < size) {
                val at = group[head++]
                val col = at % 6
                val row = at / 6
                if (col < 5) size = join(pixels, types, seen, group, size, type, at, at + 1, col, row, true)
                if (col > 0) size = join(pixels, types, seen, group, size, type, at, at - 1, col - 1, row, true)
                if (row < 5) size = join(pixels, types, seen, group, size, type, at, at + 6, col, row, false)
                if (row > 0) size = join(pixels, types, seen, group, size, type, at, at - 6, col, row - 1, false)
            }
            settle(group, size, type, corners, centres)
        }
    }

    /** Queues [next] when it's the same type as [at] and the gap after tile ([gapCol], [gapRow]) is filled in. */
    private fun join(
        pixels: ByteArray, types: Array<RoomType?>, seen: BooleanArray, group: IntArray, size: Int,
        type: RoomType, at: Int, next: Int, gapCol: Int, gapRow: Int, across: Boolean,
    ): Int {
        if (seen[next] || types[next] != type) return size
        val x = DungeonScan.startX + gapCol * DungeonScan.roomGap + if (across) DungeonScan.connectionGap else 0
        val z = DungeonScan.startY + gapRow * DungeonScan.roomGap + if (across) 0 else DungeonScan.connectionGap
        if (pixel(pixels, x, z) == BLANK) return size
        seen[next] = true
        group[size] = next
        return size + 1
    }

    private fun settle(group: IntArray, size: Int, type: RoomType, corners: ByteArray, centres: ByteArray) {
        val grid = DungeonScan.tiles
        var room: DungeonRoom? = null
        for (i in 0 until size) {
            room = grid[group[i]].room
            if (room != null) break
        }

        if (room != null) {
            for (i in 0 until size) {
                val tile = grid[group[i]]
                if (tile.room === room) continue
                tile.room = room
                room.addSegment(tile)
            }
            if (room.highestBlock == null) room.inferLayoutFromMap()
        } else {
            var minCol = 5
            var minRow = 5
            for (i in 0 until size) {
                minCol = minOf(minCol, group[i] % 6)
                minRow = minOf(minRow, group[i] / 6)
            }
            room = DungeonRoom(type, IVec2(minCol, minRow))
            DungeonScan.rooms.add(room)
            for (i in 0 until size) {
                val tile = grid[group[i]]
                tile.room = room
                room.addSegment(tile)
            }
            room.inferLayoutFromMap()
        }

        room.mapSeen = true

        for (i in 0 until size) {
            val centre = centres[group[i]]
            val now = room.checkmark
            val plain = centre == corners[group[i]]
            val mark = when {
                plain && (now == MapCheckmark.UNDISCOVERED || now == MapCheckmark.QUESTION_MARK) -> MapCheckmark.NONE
                plain && now == MapCheckmark.RED && room.type == RoomType.PUZZLE -> MapCheckmark.NONE
                else -> MapCheckmark.fromMapColor(centre)
            }
            if (mark == null || mark == now) continue
            room.checkmark = mark
            if (mark == MapCheckmark.GREEN) room.foundSecrets = room.data?.maxSecrets ?: room.foundSecrets
            CheckmarkUpdateEvent(room, mark).postAndCatch()
        }
    }

    // Between two rooms the map shows, the map is right about doors.
    private fun dropMissingDoors(pixels: ByteArray, types: Array<RoomType?>) {
        val gap = DungeonScan.roomGap
        val half = DungeonScan.roomSize / 2
        val link = DungeonScan.connectionGap
        for (t in 0 until 36) {
            if (types[t] == null) continue
            val col = t % 6
            val row = t / 6
            val x = DungeonScan.startX + col * gap
            val z = DungeonScan.startY + row * gap
            if (col < 5 && types[t + 1] != null && pixel(pixels, x + link, z + half) == BLANK)
                forbid(col, row, DoorRotation.Horizontal)
            if (row < 5 && types[t + 6] != null && pixel(pixels, x + half, z + link) == BLANK)
                forbid(col, row, DoorRotation.Vertical)
        }
    }

    private fun forbid(col: Int, row: Int, rotation: DoorRotation) {
        val key = doorKey(col, row, rotation)
        DungeonScan.mapNoDoors.add(key)
        DungeonScan.doors.remove(key)
    }

    private fun doorKey(col: Int, row: Int, rotation: DoorRotation): IVec2 {
        val step = rotation.offset
        return IVec2(2 * col - 12 + step.x, 2 * row - 12 + step.z)
    }

    private fun markDoor(col: Int, row: Int, rotation: DoorRotation, type: DoorType) {
        val key = doorKey(col, row, rotation)
        DungeonScan.mapNoDoors.remove(key)
        val door = DungeonScan.doors[key]
        if (door != null) door.type = type
        else DungeonScan.doors.putIfAbsent(key, DungeonDoor(IVec2(col, row), rotation, type, Colors.WHITE))?.let { it.type = type }
    }

    private fun pixel(pixels: ByteArray, x: Int, z: Int): Byte =
        if (x < 0 || z < 0 || x >= SIDE || z >= SIDE) BLANK else pixels[z * SIDE + x]
}
