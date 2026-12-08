package com.engineerclient.mappred

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.*

object FloorStats {
    val MISSING_1 = setOf("Deathmite", "Wizard", "Buttons", "Lava Ravine", "Withermancer", "Well", "Zodd", "Ice Fill", "Ice Path", "Quiz", "Boulder", "Lower Blaze", "Higher Blaze", "Shadow Assassin", "King Midas")
    val MISSING_2 = MISSING_1
    val MISSING_3 = setOf("Wizard", "Buttons", "Lava Ravine", "Withermancer", "Zodd", "Ice Fill", "Quiz")
    val MISSING_4 = setOf("Zodd", "Ice Fill")
    val MISSING_5 = setOf("Ice Fill")
    val MISSING_6 = MISSING_5
}

class FloorRules(val floor: Int, val w: Int, val h: Int, val puzzleColumn: Boolean, val missingNames: Set<String>) {
    companion object {
        val F1 = FloorRules(1, 4, 5, false, FloorStats.MISSING_1)
        val F2 = FloorRules(2, 5, 5, false, FloorStats.MISSING_2)
        val F3 = FloorRules(3, 5, 5, false, FloorStats.MISSING_3)
        val F4 = FloorRules(4, 5, 5, true, FloorStats.MISSING_4)
        val F5 = FloorRules(5, 5, 6, true, FloorStats.MISSING_5)
        val F6 = FloorRules(6, 5, 6, true, FloorStats.MISSING_6)
        val F7 = FloorRules(7, 6, 6, false, emptySet())
        fun of(floor: Int): FloorRules? = when (floor) { 1 -> F1; 2 -> F2; 3 -> F3; 4 -> F4; 5 -> F5; 6 -> F6; 7 -> F7; else -> null }
    }
}

class RoomName(val name: String, val pool: Int, val secrets: Int, val seen: Int)

object MapStats {
    const val POOL_1X1 = 5; const val POOL_PUZZLE = 6; const val POOL_TRAP = 7; const val POOL_YELLOW = 8
    const val POOL_RARE = 9; const val POOL_BLOOD = 10; const val POOL_FAIRY = 11; const val POOL_ENTRANCE = 12; const val POOLS = 13

    private fun rn(name: String, pool: Int, secrets: Int, seen: Int) = RoomName(name, pool, secrets, seen)
    val NAMES = listOf(
        rn("Bridges", 0, 6, 509), rn("Gold", 0, 1, 504), rn("Crypt", 0, 5, 489), rn("Balcony", 0, 4, 480), rn("Mage", 0, 4, 479),
        rn("Grass Ruin", 0, 3, 477), rn("Redstone Warrior", 0, 3, 473), rn("Archway", 0, 3, 465), rn("Pedestal", 0, 5, 462), rn("Purple Flags", 0, 5, 461),
        rn("Doors", 0, 5, 461), rn("Pressure Plates", 0, 6, 457), rn("Skull", 0, 2, 455), rn("Grand Library", 0, 4, 448),
        rn("Deathmite", 1, 6, 967), rn("Catwalk", 1, 6, 943), rn("Gravel", 1, 6, 919), rn("Diagonal", 1, 4, 912), rn("Red Blue", 1, 4, 903), rn("Slime", 1, 5, 900), rn("Wizard", 1, 4, 890),
        rn("Hallway", 2, 3, 960), rn("Waterfall", 2, 8, 942), rn("Mossy", 2, 4, 919), rn("Pit", 2, 5, 915), rn("Quartz Knight", 2, 7, 899), rn("Pipes", 2, 7, 888),
        rn("Buttons", 3, 5, 723), rn("Stairs", 3, 4, 714), rn("Cathedral", 3, 8, 710), rn("Flags", 3, 7, 707), rn("Museum", 3, 5, 707), rn("Supertall", 3, 6, 697), rn("Rails", 3, 9, 688), rn("Mines", 3, 10, 671), rn("Atlas", 3, 6, 632),
        rn("Dino Site", 4, 4, 642), rn("Lava Ravine", 4, 6, 626), rn("Pirate", 4, 6, 616), rn("Layers", 4, 8, 610), rn("Market", 4, 5, 604), rn("Spider", 4, 9, 601), rn("Withermancer", 4, 4, 599), rn("Melon", 4, 7, 596), rn("Chambers", 4, 5, 587), rn("Well", 4, 7, 584), rn("Altar", 4, 6, 538),
        rn("Double Diamond", 5, 3, 613), rn("Andesite", 5, 2, 607), rn("Chains", 5, 2, 607), rn("Basement", 5, 1, 607), rn("Long Hall", 5, 3, 605), rn("Mushroom", 5, 1, 604), rn("Scaffolding", 5, 2, 603), rn("Painting", 5, 2, 602), rn("Mural", 5, 1, 596), rn("Staircase", 5, 3, 594),
        rn("Small Waterfall", 5, 2, 589), rn("Redstone Crypt", 5, 3, 587), rn("Prison Cell", 5, 1, 585), rn("Perch", 5, 2, 585), rn("Blue Skulls", 5, 1, 579), rn("Raccoon", 5, 4, 578), rn("Zodd", 5, 1, 570), rn("Locked Away", 5, 1, 567), rn("Tomioka", 5, 0, 555), rn("Big Red Flag", 5, 2, 551),
        rn("Red Green", 5, 3, 494), rn("Overgrown", 5, 3, 485), rn("Temple", 5, 3, 484), rn("Leaves", 5, 1, 457), rn("Sloth", 5, 1, 450), rn("Dome", 5, 2, 450), rn("Cage", 5, 1, 449), rn("Beams", 5, 2, 446), rn("Dip", 5, 2, 439), rn("Banners", 5, 1, 430),
        rn("Duncan", 5, 1, 411), rn("Lots Of Floors", 5, 3, 401), rn("Steps", 5, 1, 375), rn("Small Stairs", 5, 2, 370), rn("Dueces", 5, 3, 365), rn("Ritual", 5, 3, 363), rn("Arrow Trap", 5, 1, 361), rn("Jumping Skulls", 5, 1, 359), rn("Cell", 5, 1, 358), rn("Silver Sword", 5, 1, 354),
        rn("Sarcophagus", 5, 3, 351), rn("Hall", 5, 0, 350), rn("Water", 5, 2, 350), rn("Admin", 5, 0, 348), rn("Overgrown Chains", 5, 2, 344), rn("Mirror", 5, 1, 343), rn("Cages", 5, 2, 341), rn("End", 5, 2, 339), rn("Slabs", 5, 2, 335), rn("Redstone Key", 5, 3, 331),
        rn("Spikes", 5, 3, 331), rn("Drop", 5, 2, 326), rn("Criss-Cross", 5, 1, 320), rn("Granite", 5, 2, 319), rn("Cobble Wall Pillar", 5, 2, 109), rn("Knight", 5, 3, 98), rn("Multicolored", 5, 1, 96), rn("Black Flag", 5, 3, 96), rn("Logs", 5, 4, 94), rn("Carpets", 5, 1, 93),
        rn("Quad Lava", 5, 2, 89), rn("Golden Oasis", 5, 1, 78),
        rn("Ice Fill", 6, 0, 1366), rn("Creeper Beams", 6, 0, 1337), rn("Three Weirdos", 6, 0, 1336), rn("Ice Path", 6, 0, 1333), rn("Quiz", 6, 0, 1329), rn("Water Board", 6, 0, 1321), rn("Teleport Maze", 6, 0, 1319), rn("Tic Tac Toe", 6, 1, 1294), rn("Boulder", 6, 0, 1266), rn("Lower Blaze", 6, 1, 1191), rn("Higher Blaze", 6, 1, 1108),
        rn("New Trap", 7, 3, 2931), rn("Old Trap", 7, 4, 1563),
        rn("Default", 8, 0, 1746), rn("Shadow Assassin", 8, 0, 945), rn("King Midas", 8, 0, 903), rn("Dragon", 8, 0, 900),
        rn("Vinny 8 Ball", 9, 1, 20), rn("Stone Window", 9, 2, 13), rn("Rare Pillars", 9, 1, 12), rn("Rare Overgrown", 9, 3, 12), rn("Lava Pit", 9, 3, 11), rn("Trinity", 9, 4, 9), rn("Rail Track", 9, 3, 8), rn("Tombstone", 9, 2, 8), rn("Three Floors", 9, 1, 8), rn("Sand Dragon", 9, 1, 7), rn("Rare Carpets", 9, 1, 1),
        rn("Blood", 10, 0, 4494), rn("Fairy", 11, 0, 4494), rn("Entrance", 12, 0, 4494),
    )

    private val rates: Map<String, Double> by lazy {
        buildMap {
            for ((_, names) in NAMES.groupBy { it.pool }) {
                if (names.size < 2) continue
                val mean = names.sumOf { it.seen.toDouble() } / names.size
                if (mean <= 0) continue
                val df = names.size - 1.0
                if (names.sumOf { (it.seen - mean) * (it.seen - mean) / mean } <= df + 3 * sqrt(2 * df)) for (r in names) put(r.name, mean)
            }
        }
    }
    fun rate(n: RoomName): Double = rates[n.name] ?: n.seen.toDouble()
    fun meanSecrets(skip: Set<String> = emptySet()): DoubleArray = DoubleArray(POOLS) { p ->
        val left = NAMES.filter { it.pool == p && it.name !in skip }.ifEmpty { NAMES.filter { it.pool == p } }
        val seen = left.sumOf { it.seen.toDouble() }
        if (seen > 0) left.sumOf { it.secrets * it.seen.toDouble() } / seen else 0.0
    }
}

class SecretNames @JvmOverloads constructor(used: Set<String>, private val targets: IntArray, missing: Set<String> = emptySet(), private val factor: (RoomName) -> Double = { 1.0 }) {
    val avail: Array<List<RoomName>> = (if (used.any { it in BLAZES }) used + BLAZES else used).let { taken ->
        Array(MapStats.POOLS) { p -> MapStats.NAMES.filter { it.pool == p && it.name !in taken && it.name !in missing } }
    }
    private fun weight(n: RoomName) = MapStats.rate(n) * factor(n)
    private val poolWeight = DoubleArray(MapStats.POOLS) { p -> avail[p].sumOf(::weight) }
    private class Box(val result: Result?)
    private val cache = ConcurrentHashMap<String, Box>()
    private val maxT = targets.maxOrNull() ?: -1

    class Result(val likelihood: Double, val byPool: Map<Int, DoubleArray>)

    fun solve(pools: IntArray): Result? {
        if (targets.isEmpty()) return null
        val sorted = pools.sortedArray(); val key = sorted.joinToString(",")
        cache[key]?.let { return it.result }
        return cache.getOrPut(key) { Box(count(sorted)) }.result
    }

    private fun count(pools: IntArray): Result {
        if (pools.isEmpty()) return Result(if (0 in targets) 1.0 else 0.0, emptyMap())
        val byPool = pools.toList().groupingBy { it }.eachCount(); val ps = byPool.keys.toIntArray(); val top = maxOf(maxT, 0) + 1
        val w = Array(ps.size) { j -> DoubleArray(avail[ps[j]].size) { weight(avail[ps[j]][it]) / poolWeight[ps[j]] } }
        val sec = Array(ps.size) { j -> IntArray(avail[ps[j]].size) { avail[ps[j]][it].secrets } }
        val fact = DoubleArray(ps.size) { j -> (1..byPool.getValue(ps[j])).fold(1.0) { a, b -> a * b } }
        val f = Array(ps.size) { j -> sets(w[j], sec[j], byPool.getValue(ps[j]), -1, top).also { a -> for (s in a.indices) a[s] *= fact[j] } }
        val rest = Array(ps.size) { j -> var a = DoubleArray(top).also { it[0] = 1.0 }; for (o in ps.indices) if (o != j) a = conv(a, f[o], top); a }
        val all = conv(rest[0], f[0], top)
        val total = targets.sumOf { if (it in 0 until top) all[it] else 0.0 }
        val out = buildMap {
            for (j in ps.indices) {
                val k = byPool.getValue(ps[j])
                put(ps[j], DoubleArray(w[j].size) { i ->
                    if (total <= 0) return@DoubleArray 0.0
                    val with = sets(w[j], sec[j], k - 1, i, top); var sum = 0.0
                    for (t in targets) for (s in 0 until top) {
                        val o = t - s - sec[j][i]
                        if (with[s] > 0 && o in 0 until top) sum += with[s] * rest[j][o]
                    }
                    sum * w[j][i] * fact[j] / k / total
                })
            }
        }
        return Result(total, out)
    }

    private fun sets(w: DoubleArray, sec: IntArray, k: Int, skip: Int, top: Int): DoubleArray {
        val e = Array(k + 1) { DoubleArray(top) }; e[0][0] = 1.0
        for (i in w.indices) if (i != skip) for (j in minOf(k, i + 1) downTo 1) {
            val from = e[j - 1]; val to = e[j]
            for (s in top - 1 downTo sec[i]) if (from[s - sec[i]] != 0.0) to[s] += w[i] * from[s - sec[i]]
        }
        return e[k]
    }

    private fun conv(a: DoubleArray, b: DoubleArray, top: Int): DoubleArray {
        val o = DoubleArray(top)
        for (x in a.indices) if (a[x] != 0.0) for (y in 0 until top - x) if (b[y] != 0.0) o[x + y] += a[x] * b[y]
        return o
    }

    companion object {
        val BLAZES = setOf("Lower Blaze", "Higher Blaze")
        fun totals(found: Int, percent: Float): IntArray {
            if (found <= 0 || percent <= 0f) return IntArray(0)
            if (percent >= 100f) return intArrayOf(found)
            val lo = ceil(100.0 * found / (percent + 0.05)).toInt()
            val hi = floor(100.0 * found / maxOf(percent - 0.05, 0.001)).toInt()
            return if (hi < lo || hi - lo > 40) IntArray(0) else (maxOf(lo, found)..hi).toList().toIntArray()
        }
    }
}
