package com.engineerclient.waterboard

import com.google.gson.JsonParser

// Precomputed Water Board plans (assets/engineerclient/waterboard/plans.json): {layouts:[{id, rows:[str]}], plans:[{layout, rotation, closed, objective, flips:[[tick,lever]], window:[[lo,hi]] per flip, solvedAt}]}.
// Per Hypixel board (4) × rotation × closed-gate set × Objective: best plan from fresh board. Matched by Geometry.parse rows exactly: board already flipped isn't in table -> live planner.
// Ticks from fresh board's tick 0 (first flip ≥1); Entry.at shifts to first lever press (fresh board runs same whenever started).
object PlanTable {
    class Entry(private val flips: List<Flip>, private val solvedAt: Int, private val window: List<IntRange>) {
        fun at(start: Int): Plan {
            val d = start - flips[0].tick
            return Plan(flips.map { Flip(it.tick + d, it.lever) }, solvedAt + d, 0.0, window)
        }
    }

    private class Table(val layouts: List<List<String>>, val plans: Map<Int, Entry>)

    private val ROTATIONS = listOf("NORTH", "EAST", "SOUTH", "WEST")

    private val table: Table? by lazy { runCatching { read() }.getOrNull() }

    private fun key(layout: Int, rotation: String, closed: Int, objective: Objective) =
        ((layout * 4 + ROTATIONS.indexOf(rotation)) * 32 + closed) * Objective.entries.size + objective.ordinal

    private fun read(): Table {
        val text = PlanTable::class.java.getResourceAsStream("/assets/engineerclient/waterboard/plans.json")!!.bufferedReader().readText()
        val root = JsonParser.parseString(text).asJsonObject
        val layouts = root["layouts"].asJsonArray.sortedBy { it.asJsonObject["id"].asInt }.map { l -> l.asJsonObject["rows"].asJsonArray.map { it.asString } }
        val plans = HashMap<Int, Entry>()
        for (e in root["plans"].asJsonArray) {
            val o = e.asJsonObject
            val obj = runCatching { Objective.valueOf(o["objective"].asString) }.getOrNull() ?: continue
            val flips = o["flips"].asJsonArray.map { val a = it.asJsonArray; Flip(a[0].asInt, a[1].asInt) }
            val window = o["window"].asJsonArray.map { val a = it.asJsonArray; a[0].asInt..a[1].asInt }
            if (flips.isEmpty() || window.size != flips.size) continue
            plans[key(o["layout"].asInt, o["rotation"].asString, o["closed"].asInt, obj)] = Entry(flips, o["solvedAt"].asInt, window)
        }
        return Table(layouts, plans)
    }

    // load early so first board doesn't wait
    fun load() { table }

    // Board index for Geometry.parse rows (top first), or -1.
    fun layoutOf(rows: List<String>): Int = table?.layouts?.indexOfFirst { it == rows } ?: -1

    fun lookup(layout: Int, rotation: String, closed: Int, objective: Objective): Entry? =
        if (layout < 0) null else table?.plans?.get(key(layout, rotation, closed, objective))
}
