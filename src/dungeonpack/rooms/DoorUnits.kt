package com.engineerclient.dungeonpack.rooms

import com.engineerclient.dungeonpack.pack.DungeonFrame
import com.engineerclient.dungeonpack.pack.doors.DoorPack
import com.engineerclient.dungeonpack.pack.doors.DoorUnit
import com.engineerclient.dungeonpack.pack.DoorKind
import kotlin.math.abs
import kotlin.random.Random

// Hypixel door as blocks (ads-handoffs results/room-doors.md): one UNIT pasted over gap column + 3 planes into each room (dd -3..3, a 13..17, y 66..73),
// then floor y 68 under dd -2..2 x a 12..18. Unit = one of 6 ordinary styles, uniform 1/6 per door, independent; wither/fairy door writes style's key cells (heads) over it.
// Entrance + blood have own units. Body fills opening (DoorGeometry.bodyEdits). Cells in pack's S-axis frame; E-axis door = 3 quarter turns (`z = min + 30 - a`).
object DoorUnits {
    const val FLOOR_Y = 68
    const val DD_MAX = 3
    const val A_MIN = 13
    const val A_MAX = 17

    fun cell(slot: Slot, dd: Int, a: Int): Pair<Int, Int> = when (slot.axis) {
        'S' -> (DungeonFrame.tileMin(slot.tx) + a) to (DungeonFrame.tileMin(slot.tz) + 31 + dd)
        else -> (DungeonFrame.tileMin(slot.tx) + 31 + dd) to (DungeonFrame.tileMin(slot.tz) + 30 - a)
    }

    fun turns(slot: Slot): Int = if (slot.axis == 'S') 0 else 3

    // per-door rng; same seed -> same dungeon
    fun random(slot: Slot, seed: Long): Random = Random(seed xor ((slot.axis.code * 36 + slot.tx * 6 + slot.tz + 1).toLong() * -0x61c8864680b583ebL))

    fun unitFor(pack: DoorPack, kind: DoorKind, rnd: Random): DoorUnit = when (kind) {
        DoorKind.ENTRANCE -> pack.entrance
        DoorKind.BLOOD -> pack.blood
        else -> pack.styles[rnd.nextInt(pack.styles.size)]
    }

    // order: unit (+ key heads on wither/fairy), floor, body. floorAt: rooms' block at y 68 as pasted (open/closed look); keepAt: block w/o door (closed look). null = air/no room.
    fun edits(pack: DoorPack, slot: Slot, kind: DoorKind, seed: Long, keepAt: (Int, Int) -> Block? = { _, _ -> null },
              floorAt: (Int, Int) -> Block?): List<Edit> = buildList {
        val rnd = random(slot, seed)
        val unit = unitFor(pack, kind, rnd)
        val key = kind == DoorKind.WITHER || kind == DoorKind.FAIRY
        val head = when { unit === pack.blood -> pack.bloodHead; key -> pack.keyHead; else -> pack.plainHead }
        val q = turns(slot)
        val cells = if (key) unit.cells.associateBy { Triple(it.dd, it.a, it.y) } + unit.keyCells.associateBy { Triple(it.dd, it.a, it.y) }
            else unit.cells.associateBy { Triple(it.dd, it.a, it.y) }
        for (c in cells.values) {
            val (x, z) = cell(slot, c.dd, c.a)
            add(Edit(x, c.y, z, c.state, q, if ("player_" in c.state) head else null))
        }
        addAll(floor(slot, unit, rnd, keepAt, floorAt))
        addAll(DoorGeometry.bodyEdits(slot, kind))
    }

    // P(outer column cell, a 12/18, all 5 planes, keeps existing block; air in gap). n 8,907, +-1.0%
    const val OUTER_KEEP = 0.535
    // P(cell under pillars, a 13/17, all 5 planes, = styleFloor). n 20,254, +-0.7%
    const val PILLAR_STYLE = 0.29
    // P(opening cell, a 14..16, room plane dd +-1/+-2, keeps room's block). n 4,104, +-1.1%; never in gap
    const val OPEN_KEEP = 0.167

    // PA_SB: polished andesite under arch planes, stone bricks under frame
    fun styleFloor(unit: DoorUnit, dd: Int): String = "minecraft:" + when (unit.name) {
        "SPRUCE" -> "spruce_planks"
        "BLOOD" -> "nether_bricks"
        "COBBLE_ACACIA" -> "cobblestone"
        "PA_SB" -> if (abs(dd) == 2) "polished_andesite" else "stone_bricks"
        else -> "stone_bricks"
    }

    // Floor y 68, dd -2..2 x a 12..18, per Hypixel (ads-handoffs results/room-doors-floor.md; 2,774 doors / 140 runs). Sources: 6 room cells a 14..16 at dd +-3.
    // Drawn cell = uniform over DISTINCT source blocks; half slab -> full block; stair keeps facing (vanilla shapes it). Pre-draw: may keep (OUTER_KEEP, OPEN_KEEP) or take style (PILLAR_STYLE).
    // Matches recordings as often as two draws of the rule agree (ratio 0.98-1.02 every cell class). UNMEASURED: air/fluid sources (skipped; stone if none left).
    fun floor(slot: Slot, unit: DoorUnit, rnd: Random, keepAt: (Int, Int) -> Block?, floorAt: (Int, Int) -> Block?): List<Edit> = buildList {
        val sources = buildList {
            for (dd in listOf(-DD_MAX, DD_MAX)) for (a in A_MIN + 1..A_MAX - 1) {
                val (x, z) = cell(slot, dd, a)
                floorAt(x, z)?.let { b -> drawable(b)?.let { add(it) } }
            }
        }.distinctBy { it.kind() }.ifEmpty { listOf(Block(STONE)) }
        for (dd in -2..2) for (a in 12..18) {
            val (x, z) = cell(slot, dd, a)
            val u = rnd.nextDouble()
            val kept = when (a) {
                12, 18 -> u < OUTER_KEEP
                A_MIN, A_MAX -> false
                else -> dd != 0 && u < OPEN_KEEP
            }
            val b = when {
                kept -> if (dd == 0) Block(AIR) else keepAt(x, z) ?: Block(AIR)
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
        return Block("minecraft:" + when {
            m in WOODS -> "${m}_planks"
            m.endsWith("brick") -> "${m}s"
            m == "quartz" -> "quartz_block"
            else -> m
        })
    }

    // distinctness key: state minus stair shape; + turn only if state has a direction
    private fun Block.kind(): String {
        val s = state.replace(SHAPE, "")
        return if (DIRECTED.containsMatchIn(s)) "$s@${quarterTurns.mod(4)}" else s
    }

    private val SHAPE = Regex(",?shape=\\w+")
    private val DIRECTED = Regex("facing=|axis=|rotation=")
    private val WOODS = setOf("oak", "spruce", "birch", "jungle", "acacia", "dark_oak", "mangrove", "cherry", "pale_oak")
    private val NOT_SOURCES = setOf("minecraft:air", "minecraft:cave_air", "minecraft:water", "minecraft:lava")

    private const val AIR = "minecraft:air"
    private const val STONE = "minecraft:stone"
}
