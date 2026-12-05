package com.engineerclient.storm

import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

// Worked out from recorded F7 runs. Hypixel checks every [CHECK_PERIOD] ticks from the phase start (his
// wither appears a tick before "Pathetic Maxor"). Crushed when his feet are in the pillar's 6x6 zone, his
// head is at or above its lowest block, and it stepped down within [ARMED_TICKS].
object StormCrush {

    const val CHECK_PERIOD = 20

    // Recordings put it between 3.000 (crushed) and 3.41 (not): since the Oct 2026 boss update pinned crushes
    // often have his feet at y 173.00-173.06 under a pillar bottom of 176, where eye height (2.975) would miss.
    const val HEAD = 3.0

    // Crushes came up to 60 ticks after the last step down, none at 63 or later.
    const val ARMED_TICKS = 60

    const val ZONE = 6
    const val PILLAR = 7

    // Red never moved in any recorded F7 run; it's here so the hitbox still shows beside it.
    data class Pillar(val name: String, val colour: String, val minX: Int, val minZ: Int) {
        // Every layer of the pillar moves together.
        val columnX get() = minX + 3
        val columnZ get() = minZ + 3
    }

    val PILLARS = listOf(
        Pillar("Purple", "§5", 97, 62),
        Pillar("Yellow", "§e", 43, 62),
        Pillar("Green", "§a", 43, 38),
        Pillar("Red", "§c", 97, 38),
    )

    const val TOP = 204
    const val FLOOR = 169

    // Negative is how far outside.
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

    // Both >= 0 means Storm is where the check wants him.
    data class Verdict(val pillar: Pillar, val inset: Double, val head: Double?) {
        val inside: Boolean get() = inset >= 0 && head != null && head >= 0
    }

    fun judge(p: Pillar, x: Double, y: Double, z: Double, bottom: Int?): Verdict =
        Verdict(p, inset(p, x, z), bottom?.let { headAbove(y, it) })

    fun isCheck(ticks: Int): Boolean = ticks > 0 && ticks % CHECK_PERIOD == 0
}
