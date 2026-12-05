package com.engineerclient.storm

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// Storm crush rule from recorded F7 runs; pure (headless tests). Hypixel checks every CHECK_PERIOD server ticks from phase start (his
// wither spawns 1t before "Pathetic Maxor, just like expected."); all crush lines on that grid +-1t. Crushed iff feet in pillar's 6x6
// zone [minX, minX+6] x [minZ, minZ+6] (pillar's 7x7 shifted 0.5 to -x/-z), head (feet+HEAD) >= pillar's lowest block, pillar stepped
// down within ARMED_TICKS. equiv: 1x1 column at Storm pos (-x/-z corner) fits in 7x7 incl rounded corners = Sub Splits Show Crush Info hitbox
object StormCrush {

    const val CHECK_PERIOD = 20

    // between 3.000 (crushed) and 3.41 (not) in recordings. post Oct 2026: pinned crushes often feet y173.00-173.06 under bottom 176;
    // wither eye height 2.975 would miss
    const val HEAD = 3.0

    // crushes seen up to 60t after last step down, none >= 63
    const val ARMED_TICKS = 60

    const val ZONE = 6
    const val PILLAR = 7

    // minX/minZ = 7x7's -x/-z corner (rounded pillar 37 blocks inside); colour = terracotta below. Red never moved in recorded F7; kept for hitbox
    data class Pillar(val name: String, val colour: String, val minX: Int, val minZ: Int) {
        // piston column; all layers move together
        val columnX get() = minX + 3
        val columnZ get() = minZ + 3
    }

    val PILLARS = listOf(
        Pillar("Purple", "§5", 97, 62),
        Pillar("Yellow", "§e", 43, 62),
        Pillar("Green", "§a", 43, 38),
        Pillar("Red", "§c", 97, 38),
    )

    // bottom scan TOP down to just above FLOOR
    const val TOP = 204
    const val FLOOR = 169

    // sideways inset into zone; negative = outside
    fun inset(p: Pillar, x: Double, z: Double): Double =
        min(min(x - p.minX, p.minX + ZONE - x), min(z - p.minZ, p.minZ + ZONE - z))

    fun distance(p: Pillar, x: Double, z: Double): Double {
        val dx = max(max(p.minX - x, 0.0), x - (p.minX + ZONE))
        val dz = max(max(p.minZ - z, 0.0), z - (p.minZ + ZONE))
        return hypot(dx, dz)
    }

    fun nearest(x: Double, z: Double): Pillar = PILLARS.minBy { distance(it, x, z) }

    fun headAbove(y: Double, bottom: Int): Double = y + HEAD - bottom

    fun armed(lastStep: Int?, now: Int): Boolean = lastStep != null && now - lastStep in 0..ARMED_TICKS

    // inset, head both >= 0 -> Storm where check wants
    data class Verdict(val pillar: Pillar, val inset: Double, val head: Double?) {
        val inside: Boolean get() = inset >= 0 && head != null && head >= 0
    }

    fun judge(p: Pillar, x: Double, y: Double, z: Double, bottom: Int?): Verdict =
        Verdict(p, inset(p, x, z), bottom?.let { headAbove(y, it) })

    // falling pillar cells change on (t - start) % 4 == 0 (lossless BR/DR, start = check grid origin); shift for a start a tick off, 0 if 2 off
    fun stepFix(t: Int, start: Int): Int = when (Math.floorMod(t - start, 4)) { 1 -> 1; 3 -> -1; else -> 0 }

    fun isCheck(ticks: Int): Boolean = ticks > 0 && ticks % CHECK_PERIOD == 0
}
