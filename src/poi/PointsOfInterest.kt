package com.engineerclient.poi

// F7/M7 boss team spots (early enters: stand in next P3 section before gate opens, others leap). id goes over party link (PoiWire): never reuse.
// Box = standable ground from boss blocks (P3 Sim arena.bin) + air above; not recorded leap targets (people mis-leap). Verified: player dropped across each box lands on spot, never lava/lower.
// EE2: quartz platform before S2 device (Lights), feet 132. Not S2 floor by 3rd terminal (ruled not an EE). EE3: walkway over lava at S2/S3 corner, feet 109; not the entry walkway z 111-112 x 8-9 (not an EE).
// EE3_HIGH: slab ledge S3 east wall, feet 121.5; niche pre-agreed strat -> counted only w/ own EE Highlight setting. EE4: walkway S4 corridor -> core door, feet 115, ends z 54 where Recore core box starts.
// SS: before S1 device (Simon Says), feet 120, leapt to during S1.
object PointsOfInterest {
    // feet-position box, corners any order; inclusive except far z (EE4 stops where core starts)
    class Box(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double, private val label: String) {
        val minX = minOf(x0, x1); val maxX = maxOf(x0, x1)
        val minY = minOf(y0, y1); val maxY = maxOf(y0, y1)
        val minZ = minOf(z0, z1); val maxZ = maxOf(z0, z1)
        fun contains(x: Double, y: Double, z: Double) = x >= minX && x <= maxX && y >= minY && y <= maxY && z >= minZ && z < maxZ
        override fun toString() = label
    }

    // opens: section (1-4) standing here gets you into; during: section it's leapt to in
    class Poi(val id: Int, val key: String, val label: String, val opens: Int, val during: Int, val boxes: List<Box>) {
        constructor(id: Int, key: String, label: String, opens: Int, boxes: List<Box>) : this(id, key, label, opens, opens - 1, boxes)
        fun contains(x: Double, y: Double, z: Double) = boxes.any { it.contains(x, y, z) }
        override fun toString() = label
    }

    val EE2 = Poi(1, "ee2", "EE2", 2, listOf(
        Box(57.0, 131.5, 138.0, 62.0, 136.0, 140.0, "platform"),
        Box(59.0, 131.5, 140.0, 62.0, 136.0, 143.0, "platform, by the levers"),
    ))

    val EE3 = Poi(2, "ee3", "EE3", 3, listOf(
        Box(1.0, 108.5, 98.0, 3.0, 112.0, 108.0, "walkway"),
    ))

    val EE3_HIGH = Poi(4, "ee3high", "EE3 high", 3, listOf(
        Box(18.0, 121.5, 91.0, 19.0, 125.0, 100.0, "ledge"),
    ))

    val EE4 = Poi(3, "ee4", "EE4", 4, listOf(
        Box(53.0, 114.5, 43.0, 56.0, 119.0, 51.0, "walkway"),
        Box(51.0, 113.5, 51.0, 58.0, 119.0, 53.0, "by the core door"),
        Box(52.0, 114.5, 53.0, 57.0, 119.0, 54.0, "by the core door"),
    ))

    val SS = Poi(5, "ss", "SS", 1, 1, listOf(
        Box(106.5, 119.5, 92.0, 110.0, 123.0, 97.0, "by the device"),
    ))

    val ALL: List<Poi> = listOf(EE2, EE3, EE3_HIGH, EE4, SS)

    init {
        // wire id = one spot forever (1-5 taken, 6+ free)
        check(ALL.map { it.id }.toSet().size == ALL.size && ALL.none { it.id == 0 || it.id > 255 })
    }

    fun byId(id: Int): Poi? = ALL.firstOrNull { it.id == id }

    fun at(x: Double, y: Double, z: Double): Poi? = ALL.firstOrNull { it.contains(x, y, z) }
}
