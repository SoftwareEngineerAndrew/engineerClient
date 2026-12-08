package com.engineerclient.dungeonpack.rooms

import com.engineerclient.dungeonpack.pack.*
import com.engineerclient.dungeonpack.pack.doors.*
import com.engineerclient.dungeonpack.pack.rooms.*
import com.engineerclient.dungeonpack.pack.secrets.SecretPack
import net.minecraft.commands.arguments.blocks.BlockStateParser
import net.minecraft.core.registries.BuiltInRegistries
import net.minecraft.world.level.block.Blocks
import net.minecraft.world.level.block.Rotation
import net.minecraft.world.level.block.state.BlockState
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.random.Random

object BlockStates {
    private val parsed = ConcurrentHashMap<String, BlockState>()
    fun parse(state: String): BlockState = parsed.computeIfAbsent(state) {
        try { BlockStateParser.parseForBlock(BuiltInRegistries.BLOCK, it, false).blockState() }
        catch (_: Throwable) { com.engineerclient.EngineerClient.logger.warn("[ads] unknown block state {}", it); Blocks.AIR.defaultBlockState() }
    }
    fun rotated(state: String, quarterTurns: Int): BlockState = parse(state).let { if (quarterTurns.mod(4) == 0) it else it.rotate(rotation(quarterTurns)) }
    fun rotation(quarterTurns: Int): Rotation = when (quarterTurns.mod(4)) {
        0 -> Rotation.NONE; 1 -> Rotation.CLOCKWISE_90; 2 -> Rotation.CLOCKWISE_180; else -> Rotation.COUNTERCLOCKWISE_90
    }
}

data class Slot(val axis: Char, val tx: Int, val tz: Int)
class Edit(val x: Int, val y: Int, val z: Int, val state: String, val quarterTurns: Int = 0, val texture: String? = null)
data class Block(val state: String, val quarterTurns: Int = 0)

object DoorGeometry {
    private const val SIDES = "NESW"
    fun turn(side: Char, quarterTurns: Int): Char {
        val i = SIDES.indexOf(side); require(i >= 0) { "side must be N, E, S or W, not '$side'" }
        return SIDES[(i + quarterTurns).mod(4)]
    }
    fun slotOf(tx: Int, tz: Int, side: Char): Slot? = when (side) {
        'E' -> Slot('E', tx, tz); 'W' -> Slot('E', tx - 1, tz); 'S' -> Slot('S', tx, tz); 'N' -> Slot('S', tx, tz - 1)
        else -> throw IllegalArgumentException("side must be N, E, S or W, not '$side'")
    }.takeIf { DungeonFrame.isSlot(it.axis, it.tx, it.tz) }
    fun bodyEdits(slot: Slot, kind: DoorKind): List<Edit> {
        val block = DoorModel.bodyBlock(kind) ?: return emptyList()
        val (cx, cz) = DungeonFrame.doorSpot(slot.axis, slot.tx, slot.tz)
        return DoorModel.bodyCells(cx, cz).map { Edit(it.x, it.y, it.z, block) }
    }
}

class RoomInstance(val design: RoomDesign, val volume: RoomVolume, val placement: Placement) {
    fun stateAt(x: Int, y: Int, z: Int): String? {
        val (cx, cz) = placement.toCanonical(x, z) ?: return null
        return if (volume.contains(cx, y, cz)) volume.stateAt(cx, y, cz).takeIf { it != RoomVolume.AIR } else null
    }
    fun isSolid(x: Int, y: Int, z: Int): Boolean = stateAt(x, y, z) != null
}

object DoorPlanner {
    fun plan(rooms: List<RoomInstance>, doors: Map<Slot, DoorKind>, seed: Long = 0L, pack: DoorPack = DoorPack.bundled): List<Edit> {
        val out = ArrayList<Edit>(); val looks = sides(rooms, doors, pack, out)
        for ((slot, kind) in doors.entries.sortedWith(compareBy({ it.key.axis }, { it.key.tz }, { it.key.tx }))) {
            if (kind.connected) out += DoorUnits.edits(pack, slot, kind, seed, looks::keepAt, looks::floorAt)
        }
        return out
    }
    class FloorLooks internal constructor(private val rooms: List<RoomInstance>) {
        internal val pasted = HashMap<Long, Block>(); internal val closed = HashMap<Long, Block>()
        fun floorAt(x: Int, z: Int): Block? = pasted[cellKey(x, z)] ?: base(x, z)
        fun keepAt(x: Int, z: Int): Block? = closed[cellKey(x, z)] ?: base(x, z)
        private fun base(x: Int, z: Int): Block? = rooms.firstNotNullOfOrNull { r -> r.stateAt(x, DoorUnits.FLOOR_Y, z)?.let { Block(it, r.placement.quarterTurns) } }
    }
    fun looks(rooms: List<RoomInstance>, doors: Map<Slot, DoorKind>, pack: DoorPack = DoorPack.bundled): FloorLooks = sides(rooms, doors, pack, null)
    private fun sides(rooms: List<RoomInstance>, doors: Map<Slot, DoorKind>, pack: DoorPack, out: MutableList<Edit>?): FloorLooks {
        val looks = FloorLooks(rooms)
        for (room in rooms) {
            val p = room.placement
            for (slot in room.design.slots) {
                val wt = p.worldTileOf(slot.tile.x, slot.tile.z)
                val gap = DoorGeometry.slotOf(wt.x, wt.z, DoorGeometry.turn(slot.side, p.quarterTurns))
                val connected = gap != null && doors[gap]?.connected == true
                val known = pack.side(room.design.id, slot.tile.x, slot.tile.z, slot.side) ?: continue
                val shut = known.closed ?: known.closedEstimated
                val cells = (if (connected) known.open else null) ?: shut ?: continue
                patch(room, cells, out, looks.pasted)
                if (connected && shut != null) patch(room, shut, null, looks.closed)
            }
        }
        return looks
    }
    private fun patch(room: RoomInstance, cells: List<PatchCell>, out: MutableList<Edit>?, floor: MutableMap<Long, Block>) {
        val p = room.placement
        for (c in cells) {
            val w = p.toWorld(c.x, c.y, c.z); out?.add(Edit(w.x, w.y, w.z, c.state, p.quarterTurns))
            if (w.y == DoorUnits.FLOOR_Y) floor[cellKey(w.x, w.z)] = Block(c.state, p.quarterTurns)
        }
    }
    private fun cellKey(x: Int, z: Int): Long = (x.toLong() shl 32) or (z.toLong() and 0xFFFFFFFFL)
}

object DoorUnits {
    const val FLOOR_Y = 68; const val DD_MAX = 3; const val A_MIN = 13; const val A_MAX = 17
    const val OUTER_KEEP = 0.535; const val PILLAR_STYLE = 0.29; const val OPEN_KEEP = 0.167
    private val SHAPE = Regex(",?shape=\\w+"); private val DIRECTED = Regex("facing=|axis=|rotation=")
    private val WOODS = setOf("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak")
    private val NOT_SOURCES = setOf("minecraft:air", "minecraft:cave_air", "minecraft:water", "minecraft:lava")

    fun cell(slot: Slot, dd: Int, a: Int): Pair<Int, Int> = when (slot.axis) {
        'S' -> (DungeonFrame.tileMin(slot.tx) + a) to (DungeonFrame.tileMin(slot.tz) + 31 + dd)
        else -> (DungeonFrame.tileMin(slot.tx) + 31 + dd) to (DungeonFrame.tileMin(slot.tz) + 30 - a)
    }
    fun turns(slot: Slot): Int = if (slot.axis == 'S') 0 else 3
    fun random(slot: Slot, seed: Long): Random = Random(seed xor ((slot.axis.code * 36 + slot.tx * 6 + slot.tz + 1).toLong() * -0x61c8864680b583ebL))
    fun unitFor(pack: DoorPack, kind: DoorKind, rnd: Random): DoorUnit = when (kind) {
        DoorKind.ENTRANCE -> pack.entrance; DoorKind.BLOOD -> pack.blood; else -> pack.styles[rnd.nextInt(pack.styles.size)]
    }
    fun edits(pack: DoorPack, slot: Slot, kind: DoorKind, seed: Long, keepAt: (Int, Int) -> Block? = { _, _ -> null }, floorAt: (Int, Int) -> Block?): List<Edit> = buildList {
        val rnd = random(slot, seed); val unit = unitFor(pack, kind, rnd); val key = kind == DoorKind.WITHER || kind == DoorKind.FAIRY
        val head = when { unit === pack.blood -> pack.bloodHead; key -> pack.keyHead; else -> pack.plainHead }
        val q = turns(slot)
        val cells = LinkedHashMap<Triple<Int, Int, Int>, UnitCell>().apply {
            unit.cells.forEach { put(Triple(it.dd, it.a, it.y), it) }
            if (key) unit.keyCells.forEach { put(Triple(it.dd, it.a, it.y), it) }
        }
        for (c in cells.values) { val (x, z) = cell(slot, c.dd, c.a); add(Edit(x, c.y, z, c.state, q, if ("player_" in c.state) head else null)) }
        addAll(floor(slot, unit, rnd, keepAt, floorAt)); addAll(DoorGeometry.bodyEdits(slot, kind))
    }
    fun styleFloor(unit: DoorUnit, dd: Int): String = "minecraft:" + when (unit.name) {
        "SPRUCE" -> "spruce_planks"; "BLOOD" -> "nether_bricks"; "COBBLE_ACACIA" -> "cobblestone"
        "PA_SB" -> if (abs(dd) == 2) "polished_andesite" else "stone_bricks"; else -> "stone_bricks"
    }
    fun floor(slot: Slot, unit: DoorUnit, rnd: Random, keepAt: (Int, Int) -> Block?, floorAt: (Int, Int) -> Block?): List<Edit> = buildList {
        val sources = buildList {
            for (dd in listOf(-DD_MAX, DD_MAX)) for (a in A_MIN + 1..A_MAX - 1) {
                val (x, z) = cell(slot, dd, a); floorAt(x, z)?.let { drawable(it)?.let(::add) }
            }
        }.distinctBy { it.kind() }.ifEmpty { listOf(Block("minecraft:stone")) }
        for (dd in -2..2) for (a in 12..18) {
            val (x, z) = cell(slot, dd, a); val u = rnd.nextDouble()
            val kept = when (a) { 12, 18 -> u < OUTER_KEEP; A_MIN, A_MAX -> false; else -> dd != 0 && u < OPEN_KEEP }
            val b = when {
                kept -> if (dd == 0) Block("minecraft:air") else keepAt(x, z) ?: Block("minecraft:air")
                (a == A_MIN || a == A_MAX) && u < PILLAR_STYLE -> Block(styleFloor(unit, dd))
                else -> sources[rnd.nextInt(sources.size)]
            }
            add(Edit(x, FLOOR_Y, z, b.state, b.quarterTurns))
        }
    }
    private fun drawable(b: Block): Block? {
        val name = b.state.substringBefore('[')
        if (name in NOT_SOURCES) return null
        if (!name.endsWith("_slab") || "type=double" in b.state) return b
        val m = name.removePrefix("minecraft:").removeSuffix("_slab")
        return Block("minecraft:" + when { m in WOODS -> "${m}_planks"; m.endsWith("brick") -> "${m}s"; m == "quartz" -> "quartz_block"; else -> m })
    }
    private fun Block.kind(): String { val s = state.replace(SHAPE, ""); return if (DIRECTED.containsMatchIn(s)) "$s@${quarterTurns.mod(4)}" else s }
}

object RegionEdits {
    private const val AIR = "minecraft:air"
    const val CLAY = "minecraft:blue_terracotta"
    private val SECRET_BLOCKS = setOf("chest", "trapped_chest", "lever", "player_head", "player_wall_head")
    val FIXED_HOOKS: Map<String, List<Pair<IntArray, String>>> = mapOf(
        "Entrance_Closed" to listOf(intArrayOf(14, 76, 23) to "north", intArrayOf(16, 76, 23) to "north"),
        "Red_Green" to listOf(intArrayOf(16, 83, 12) to "south", intArrayOf(16, 83, 18) to "north"),
        "Ritual" to listOf(intArrayOf(24, 66, 11) to "south", intArrayOf(24, 66, 9) to "north", intArrayOf(6, 66, 11) to "south", intArrayOf(6, 66, 9) to "north"),
        "Purple_Flags" to listOf(intArrayOf(16, 62, 26) to "north", intArrayOf(9, 62, 26) to "north"),
        "Deathmite" to listOf(intArrayOf(28, 67, 15) to "east"),
    )
    fun markerRemovals(rooms: List<RoomInstance>): List<Edit> = buildList {
        for (r in rooms) for (b in r.design.blockEntities) {
            if (!b.marker || !r.volume.contains(b.pos.x, b.pos.y, b.pos.z) || r.volume.isAir(b.pos.x, b.pos.y, b.pos.z)) continue
            if (b.pos.x % 32 == 15 && b.pos.z % 32 == 15) continue
            r.placement.toWorld(b.pos.x, b.pos.y, b.pos.z).let { add(Edit(it.x, it.y, it.z, AIR)) }
        }
    }
    fun fairyMarkers(rooms: List<RoomInstance>): List<Edit> = buildList {
        for (r in rooms) if (r.design.type.equals("fairy", true) && r.design.roofY > 0) r.placement.toWorld(0, r.design.roofY, 0).let { add(Edit(it.x, it.y, it.z, CLAY)) }
    }
    fun secretRemovals(rooms: List<RoomInstance>, secrets: SecretPack = SecretPack.bundled): List<Edit> = buildList {
        for (r in rooms) {
            val d = secrets.design(r.design.id) ?: continue
            val cells = d.sites.flatMap { listOfNotNull(it.pos, it.was) } + d.levers.map { it.pos } + d.key?.skulls?.map { it.first }.orEmpty()
            for (c in cells.distinct()) {
                if (!r.volume.contains(c.x, c.y, c.z) || (c.x % 32 == 15 && c.z % 32 == 15)) continue
                if (r.volume.stateAt(c.x, c.y, c.z).substringBefore('[').removePrefix("minecraft:") !in SECRET_BLOCKS) continue
                r.placement.toWorld(c.x, c.y, c.z).let { add(Edit(it.x, it.y, it.z, AIR)) }
            }
        }
    }
    fun fixedHooks(rooms: List<RoomInstance>): List<Edit> = buildList {
        for (r in rooms) for ((c, facing) in FIXED_HOOKS[r.design.id].orEmpty()) {
            if (!r.volume.contains(c[0], c[1], c[2])) continue
            val state = r.volume.stateAt(c[0], c[1], c[2]).takeIf { "tripwire_hook" in it } ?: continue
            r.placement.toWorld(c[0], c[1], c[2]).let { add(Edit(it.x, it.y, it.z, state.replace(Regex("facing=\\w+"), "facing=$facing"))) }
        }
    }
    fun gapWalls(rooms: List<RoomInstance>, pack: DoorPack = DoorPack.bundled): List<Edit> = buildList {
        for (r in rooms) for (c in pack.gapWalls[r.design.id].orEmpty()) r.placement.toWorld(c.x, c.y, c.z).let { add(Edit(it.x, it.y, it.z, c.state, r.placement.quarterTurns)) }
    }
    fun build(rooms: List<RoomInstance>, doors: Map<Slot, DoorKind>, seed: Long = 0L): List<Edit> =
        markerRemovals(rooms) + secretRemovals(rooms) + fairyMarkers(rooms) + fixedHooks(rooms) + gapWalls(rooms) + DoorPlanner.plan(rooms, doors, seed)
}
