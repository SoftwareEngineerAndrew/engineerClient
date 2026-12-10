package com.engineerclient.misc

import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sign
import kotlin.math.sin

// Hypixel teleport landings from alldata (content/11-items/01-teleports.md; analyses/items-teleports-br.mjs). yaw/pitch input -> Zpew can re-predict click from another start. No MC deps: world via Cells.
object TeleportLaw {
    const val STAND_EYE = 1.62
    const val SNEAK_EYE = 1.27
    // swimming/crawling: server casts from this eye regardless of sneak
    const val SWIM_EYE = 0.4

    // cell: block id (no "minecraft:"), top = collision top (0 = none)
    interface Cells {
        fun id(x: Int, y: Int, z: Int): String
        fun top(x: Int, y: Int, z: Int): Double

        // collision boxes rel. to cell (blink line check). Default (1 box up to top) exact only for full blocks + bottom slabs; provide shapes(): wall/fence = whole cell 1.5 high ends blink passing beside it (2026-11-12 misses: AOTV blinks past cobble walls/stairs)
        fun boxes(x: Int, y: Int, z: Int): List<DoubleArray> {
            val t = top(x, y, z)
            return if (t > 0.0) listOf(doubleArrayOf(0.0, 0.0, 0.0, 1.0, t, 1.0)) else emptyList()
        }
    }

    private fun box(x0: Double, y0: Double, z0: Double, x1: Double, y1: Double, z1: Double) = doubleArrayOf(x0, y0, z0, x1, y1, z1)
    private val FULL = listOf(box(0.0, 0.0, 0.0, 1.0, 1.0, 1.0))
    private val HALF = mapOf(
        "north" to box(0.0, 0.0, 0.0, 1.0, 1.0, 0.5), "south" to box(0.0, 0.0, 0.5, 1.0, 1.0, 1.0),
        "west" to box(0.0, 0.0, 0.0, 0.5, 1.0, 1.0), "east" to box(0.5, 0.0, 0.0, 1.0, 1.0, 1.0),
    )
    private val LEFT = mapOf("north" to "west", "west" to "south", "south" to "east", "east" to "north")
    private val OPP = mapOf("north" to "south", "south" to "north", "east" to "west", "west" to "east")
    private fun inter(a: DoubleArray, b: DoubleArray) = DoubleArray(6) { if (it < 3) max(a[it], b[it]) else min(a[it], b[it]) }

    // solid block collision boxes on Hypixel 1.8 server, rel. to cell (alldata query/world.mjs boxesOf = shapes blink check measured with). id w/o "minecraft:", prop = modern state prop. Non-solid -> none (line check skips)
    fun shapes(id: String, prop: (String) -> String?): List<DoubleArray> {
        if (!isSolid(id)) return emptyList()
        fun on(k: String) = prop(k).let { it != null && it != "none" && it != "false" }
        return when {
            id.endsWith("_slab") -> when (prop("type")) {
                "double" -> FULL
                "top" -> listOf(box(0.0, 0.5, 0.0, 1.0, 1.0, 1.0))
                else -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0))
            }
            id.endsWith("_stairs") -> {
                val top = prop("half") == "top"
                val slab = if (top) box(0.0, 0.5, 0.0, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, 1.0, 0.5, 1.0)
                val f = prop("facing") ?: "north"
                val l = LEFT.getValue(f); val r = OPP.getValue(l)
                val h = HALF.getValue(f)
                val up = when (prop("shape")) {
                    "outer_left" -> listOf(inter(h, HALF.getValue(l)))
                    "outer_right" -> listOf(inter(h, HALF.getValue(r)))
                    "inner_left" -> listOf(h, inter(HALF.getValue(OPP.getValue(f)), HALF.getValue(l)))
                    "inner_right" -> listOf(h, inter(HALF.getValue(OPP.getValue(f)), HALF.getValue(r)))
                    else -> listOf(h)
                }
                listOf(slab) + up.map { it.copyOf().also { b -> b[1] = if (top) 0.0 else 0.5; b[4] = if (top) 0.5 else 1.0 } }
            }
            id.endsWith("_wall") -> {
                val n = on("north"); val s = on("south"); val w = on("west"); val e = on("east")
                var x0 = 0.25; var x1 = 0.75; var z0 = 0.25; var z1 = 0.75
                if (n) z0 = 0.0; if (s) z1 = 1.0; if (w) x0 = 0.0; if (e) x1 = 1.0
                if (n && s && !w && !e) { x0 = 0.3125; x1 = 0.6875 } else if (!n && !s && w && e) { z0 = 0.3125; z1 = 0.6875 }
                listOf(box(x0, 0.0, z0, x1, 1.5, z1))
            }
            id.endsWith("_fence") -> {
                val n = on("north"); val s = on("south"); val w = on("west"); val e = on("east")
                val out = mutableListOf(box(0.375, 0.0, 0.375, 0.625, 1.5, 0.625))
                if (n || s) out += box(0.375, 0.0, if (n) 0.0 else 0.375, 0.625, 1.5, if (s) 1.0 else 0.625)
                if (w || e) out += box(if (w) 0.0 else 0.375, 0.0, 0.375, if (e) 1.0 else 0.625, 1.5, 0.625)
                out
            }
            id.endsWith("_fence_gate") -> when {
                prop("open") == "true" -> emptyList()
                prop("facing") == "north" || prop("facing") == "south" -> listOf(box(0.0, 0.0, 0.375, 1.0, 1.5, 0.625))
                else -> listOf(box(0.375, 0.0, 0.0, 0.625, 1.5, 1.0))
            }
            id == "iron_bars" || id.endsWith("glass_pane") -> {
                val n = on("north"); val s = on("south"); val w = on("west"); val e = on("east"); val any = n || s || w || e
                val out = mutableListOf<DoubleArray>()
                if ((!w || !e) && any) { if (w) out += box(0.0, 0.0, 0.4375, 0.5, 1.0, 0.5625) else if (e) out += box(0.5, 0.0, 0.4375, 1.0, 1.0, 0.5625) }
                else out += box(0.0, 0.0, 0.4375, 1.0, 1.0, 0.5625)
                if ((!n || !s) && any) { if (n) out += box(0.4375, 0.0, 0.0, 0.5625, 1.0, 0.5) else if (s) out += box(0.4375, 0.0, 0.5, 0.5625, 1.0, 1.0) }
                else out += box(0.4375, 0.0, 0.0, 0.5625, 1.0, 1.0)
                out
            }
            id.endsWith("_trapdoor") -> {
                val t = 0.1875
                if (prop("open") == "true") listOf(when (prop("facing")) {
                    "north" -> box(0.0, 0.0, 1 - t, 1.0, 1.0, 1.0); "south" -> box(0.0, 0.0, 0.0, 1.0, 1.0, t)
                    "west" -> box(1 - t, 0.0, 0.0, 1.0, 1.0, 1.0); else -> box(0.0, 0.0, 0.0, t, 1.0, 1.0)
                }) else listOf(if (prop("half") == "top") box(0.0, 1 - t, 0.0, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, 1.0, t, 1.0))
            }
            id.endsWith("_door") -> {
                val t = 0.1875; val r = prop("hinge") == "right"
                fun side(f: String?) = when (f) {
                    "east" -> box(0.0, 0.0, 0.0, t, 1.0, 1.0); "west" -> box(1 - t, 0.0, 0.0, 1.0, 1.0, 1.0)
                    "south" -> box(0.0, 0.0, 0.0, 1.0, 1.0, t); else -> box(0.0, 0.0, 1 - t, 1.0, 1.0, 1.0)
                }
                if (prop("open") != "true") listOf(side(prop("facing"))) else listOf(when (prop("facing")) {
                    "east" -> if (r) box(0.0, 0.0, 1 - t, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, 1.0, 1.0, t)
                    "west" -> if (r) box(0.0, 0.0, 0.0, 1.0, 1.0, t) else box(0.0, 0.0, 1 - t, 1.0, 1.0, 1.0)
                    "south" -> if (r) box(0.0, 0.0, 0.0, t, 1.0, 1.0) else box(1 - t, 0.0, 0.0, 1.0, 1.0, 1.0)
                    else -> if (r) box(1 - t, 0.0, 0.0, 1.0, 1.0, 1.0) else box(0.0, 0.0, 0.0, t, 1.0, 1.0)
                })
            }
            (flags(id) and F_CHEST) != 0 -> listOf(box(0.0625, 0.0, 0.0625, 0.9375, 0.875, 0.9375))
            id == "hopper" || id == "cauldron" || id == "water_cauldron" || id == "lava_cauldron" -> listOf(
                box(0.0, 0.0, 0.0, 1.0, if (id == "hopper") 0.625 else 0.3125, 1.0), box(0.0, 0.0, 0.0, 0.125, 1.0, 1.0),
                box(0.0, 0.0, 0.0, 1.0, 1.0, 0.125), box(0.875, 0.0, 0.0, 1.0, 1.0, 1.0), box(0.0, 0.0, 0.875, 1.0, 1.0, 1.0),
            )
            id.endsWith("anvil") -> listOf(if (prop("facing") == "east" || prop("facing") == "west") box(0.0, 0.0, 0.125, 1.0, 1.0, 0.875) else box(0.125, 0.0, 0.0, 0.875, 1.0, 1.0))
            id == "end_portal_frame" -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.8125, 1.0)) + (if (prop("eye") == "true") listOf(box(0.3125, 0.8125, 0.3125, 0.6875, 1.0, 0.6875)) else emptyList())
            id == "enchanting_table" -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.75, 1.0))
            id.endsWith("daylight_detector") -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.375, 1.0))
            id == "brewing_stand" -> listOf(box(0.4375, 0.0, 0.4375, 0.5625, 0.875, 0.5625), box(0.0, 0.0, 0.0, 1.0, 0.125, 1.0))
            id == "cake" -> listOf(box(0.0625 + 0.125 * (prop("bites")?.toIntOrNull() ?: 0), 0.0, 0.0625, 0.9375, 0.5, 0.9375))
            id.endsWith("_bed") -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.5625, 1.0))
            id == "soul_sand" -> listOf(box(0.0, 0.0, 0.0, 1.0, 0.875, 1.0))
            id == "dragon_egg" -> listOf(box(0.0625, 0.0, 0.0625, 0.9375, 1.0, 0.9375))
            id == "cactus" -> listOf(box(0.0625, 0.0, 0.0625, 0.9375, 0.9375, 0.9375))
            id.endsWith("_wall_head") || id.endsWith("_wall_skull") -> listOf(when (prop("facing")) {
                "north" -> box(0.25, 0.25, 0.5, 0.75, 0.75, 1.0)
                "south" -> box(0.25, 0.25, 0.0, 0.75, 0.75, 0.5)
                "west" -> box(0.5, 0.25, 0.25, 1.0, 0.75, 0.75)
                else -> box(0.0, 0.25, 0.25, 0.5, 0.75, 0.75)
            })
            id.endsWith("_head") || id.endsWith("_skull") -> listOf(box(0.25, 0.0, 0.25, 0.75, 0.5, 0.75))
            else -> FULL
        }
    }

    fun look(yaw: Float, pitch: Float): DoubleArray {
        val y = Math.toRadians(yaw.toDouble()); val p = Math.toRadians(pitch.toDouble())
        return doubleArrayOf(-sin(y) * cos(p), -sin(p), cos(y) * cos(p))
    }

    // Blink (AOTE/AOTV/Wither Impact), alldata #items.blink-ray + #items.blink-refusal, LAW = tall+body+exact; 92.7% exact over 13,443 BR casts (line check: +31 blinks, +14 refusals right).
    // steps p_i = eye + i*look, i=1..D; eye = feet+1.62 stand / 1.27 sneak. Segment p_{i-1}->p_i entering solid collision box ends walk (grazed corner). Step cell solid (1.8 material) or on >1-cell-tall block ends walk.
    // fit = feet in cell under step's (or step's cell if under is solid/tall), feet cell + above not solid, feet cell not on tall block. Non-fit step skipped, walk continues (alldata ends; 4 blinks went through 1-high iron bar gaps, 2026-11-12).
    // land at last fit (x.5, feet, z.5); none -> refused. Own-column landing refused if same spot, <1.5 up, or <0.55 down.
    // eye: override (test variant); null = sneaking's. Click right after unsneak may still cast from 1.62 (2 seen vs 2 at 1.27): client can't know server pose, keeps alldata's.
    fun blink(fx: Double, fy: Double, fz: Double, yaw: Float, pitch: Float, sneaking: Boolean, distance: Int, w: Cells, eye: Double? = null): DoubleArray? {
        val d = look(yaw, pitch)
        val ey = fy + (eye ?: if (sneaking) SNEAK_EYE else STAND_EYE)
        fun solid(x: Int, y: Int, z: Int) = isSolid(w.id(x, y, z))
        fun tall(x: Int, y: Int, z: Int) = w.top(x, y - 1, z) > 1.0
        fun feet(x: Int, y: Int, z: Int) = if (solid(x, y - 1, z) || tall(x, y - 1, z)) y else y - 1
        fun at(i: Int) = doubleArrayOf(fx + d[0] * i, ey + d[1] * i, fz + d[2] * i)
        var land: DoubleArray? = null
        for (i in 1..distance) {
            if (lineHits(at(i - 1), at(i), w)) break
            val x = floor(fx + d[0] * i).toInt(); val y = floor(ey + d[1] * i).toInt(); val z = floor(fz + d[2] * i).toInt()
            if (solid(x, y, z) || tall(x, y, z)) break
            val f = feet(x, y, z)
            if (solid(x, f, z) || tall(x, f, z) || solid(x, f + 1, z)) continue
            land = doubleArrayOf(x + 0.5, f.toDouble(), z + 0.5)
        }
        val to = land ?: return null
        if (to[0] == floor(fx) + 0.5 && to[2] == floor(fz) + 0.5) {
            val dy = to[1] - fy
            if (if (dy >= 0) dy < 1.5 else -dy < 0.55) return null
        }
        return to
    }

    // segment a->b enters a solid block's collision box (items-teleports-br lineHits)
    private fun lineHits(a: DoubleArray, b: DoubleArray, w: Cells): Boolean {
        for (x in floor(min(a[0], b[0])).toInt()..floor(max(a[0], b[0])).toInt())
            for (y in floor(min(a[1], b[1])).toInt()..floor(max(a[1], b[1])).toInt())
                for (z in floor(min(a[2], b[2])).toInt()..floor(max(a[2], b[2])).toInt()) {
                    if (!isSolid(w.id(x, y, z))) continue
                    val cell = intArrayOf(x, y, z)
                    for (k in w.boxes(x, y, z)) {
                        var t0 = 0.0; var t1 = 1.0; var ok = true
                        for (n in 0..2) {
                            val lo = cell[n] + k[n]; val hi = cell[n] + k[n + 3]
                            val s = b[n] - a[n]
                            if (abs(s) < 1e-9) { ok = a[n] >= lo && a[n] <= hi; if (!ok) break; continue }
                            val u = (lo - a[n]) / s; val v = (hi - a[n]) / s
                            t0 = max(t0, min(u, v)); t1 = min(t1, max(u, v))
                            ok = t0 < t1
                            if (!ok) break
                        }
                        if (ok) return true
                    }
                }
        return false
    }

    // Etherwarp, alldata #items.etherwarp-ray + #items.etherwarp-landing (stop='page', free='noColl'); 98.1% exact over 3,451 BR warps.
    // ray: every cell along look from eye up to distance; eye default 1.27. Sneak sent tick before click: 120ms log had 3 land from 1.62, 2026-11-12 misses 4 from 1.27 -> server pose timing invisible to client.
    // target = first stopping cell: any collision box (incl. carpet, lily pad) + signs, banners, tripwire hooks, pressure plates; never heads, ladders, flower pots, buttons, levers.
    // sign/tripwire hook -> refused (no floor); wall banner is floor. Else land on top (x.5, y+1.05, z.5), +1 cell on >1-tall block, if 2 cells there collision-free (chest counts free).
    fun etherwarp(fx: Double, fy: Double, fz: Double, yaw: Float, pitch: Float, distance: Double, w: Cells, eye: Double = SNEAK_EYE): DoubleArray? {
        val d = look(yaw, pitch)
        val e = doubleArrayOf(fx, fy + eye, fz)
        val c = IntArray(3) { floor(e[it]).toInt() }
        val s = IntArray(3) { sign(d[it]).toInt() }
        val inv = DoubleArray(3) { if (d[it] != 0.0) abs(1 / d[it]) else Double.POSITIVE_INFINITY }
        val tn = DoubleArray(3) { k -> if (s[k] > 0) (c[k] + 1 - e[k]) * inv[k] else if (s[k] < 0) (e[k] - c[k]) * inv[k] else Double.POSITIVE_INFINITY }
        var hit: IntArray? = if (stops(w.id(c[0], c[1], c[2]), w.top(c[0], c[1], c[2]))) c.copyOf() else null
        while (hit == null) {
            val k = if (tn[0] < tn[1]) (if (tn[0] < tn[2]) 0 else 2) else (if (tn[1] < tn[2]) 1 else 2)
            if (tn[k] > distance) break
            c[k] += s[k]; tn[k] += inv[k]
            if (stops(w.id(c[0], c[1], c[2]), w.top(c[0], c[1], c[2]))) { hit = c.copyOf(); break }
        }
        val (x, y, z) = hit ?: return null
        if ((flags(w.id(x, y, z)) and F_NO_FLOOR) != 0) return null
        val f = if (w.top(x, y, z) > 1.0) y + 2 else y + 1
        for (k in 0..1) if (!free(w.id(x, f + k, z), w.top(x, f + k, z))) return null
        return doubleArrayOf(x + 0.5, f + 0.05, z + 0.5)
    }

    private val STOPS_ANYWAY = Regex("_sign$|_banner$|^tripwire_hook$|_pressure_plate$")
    private val NEVER_STOPS = Regex("(_head|_skull)$|^ladder$|^(flower_pot|potted_)|_button$|^lever$")
    private val NO_FLOOR = Regex("_sign$|^tripwire_hook$")
    private val CHEST = Regex("^(chest|trapped_chest|ender_chest)$")

    private fun stops(id: String, top: Double): Boolean {
        val f = flags(id)
        return ((f and F_STOPS_ANYWAY) != 0 || top > 0.0) && (f and F_NEVER_STOPS) == 0
    }
    private fun free(id: String, top: Double) = top <= 0.0

    // Hypixel 1.8 non-solid materials (alldata query/world.mjs NOT_SOLID), ids w/o "minecraft:"; else solid
    private val NOT_SOLID = listOf(
        Regex("^(air|cave_air|void_air|water|lava|fire|soul_fire|nether_portal|end_portal|end_gateway)$"),
        Regex("(^|_)(torch|wall_torch)$"), Regex("^lever$"), Regex("_button$"), Regex("(^|_)rail$"), Regex("^redstone_wire$"),
        Regex("^tripwire(_hook)?$"), Regex("^ladder$"),
        Regex("^(flower_pot|potted_.*)$"), Regex("^(repeater|comparator)$"),
        Regex("_carpet$"), Regex("^snow$"), Regex("^vine$"),
        Regex("^cobweb$|^moving_piston$|_sign$|_banner$|_pressure_plate$"),
        Regex("^(short_grass|tall_grass|grass|fern|large_fern|dead_bush|dandelion|poppy|blue_orchid|allium|azure_bluet|.*_tulip|oxeye_daisy|sunflower|lilac|rose_bush|peony|brown_mushroom|red_mushroom|wheat|carrots|potatoes|sugar_cane|lily_pad|.*_sapling|nether_wart|melon_stem|pumpkin_stem|attached_.*_stem|cocoa)$"),
        Regex("^(wither_rose|cornflower|lily_of_the_valley|golden_dandelion|torchflower|torchflower_crop|pitcher_crop|pitcher_plant|beetroots|bush|short_dry_grass|tall_dry_grass|seagrass|tall_seagrass|kelp|kelp_plant|sweet_berry_bush|leaf_litter|pink_petals|wildflowers|cactus_flower|glow_lichen|resin_clump|spore_blossom|big_dripleaf|big_dripleaf_stem|small_dripleaf|hanging_roots|pale_hanging_moss|open_eyeblossom|closed_eyeblossom|firefly_bush|mangrove_propagule|warped_fungus|warped_roots|nether_sprouts|crimson_fungus|weeping_vines|weeping_vines_plant|twisting_vines|twisting_vines_plant|crimson_roots|cave_vines|cave_vines_plant|sculk_vein|frogspawn|light|structure_void|bubble_column)$"),
    )

    fun isSolid(blockId: String): Boolean = (flags(blockId) and F_SOLID) != 0

    private const val F_SOLID = 1
    private const val F_STOPS_ANYWAY = 2
    private const val F_NEVER_STOPS = 4
    private const val F_NO_FLOOR = 8
    private const val F_CHEST = 16

    // block ids fixed set -> regex flags cached per id
    private val FLAGS = ConcurrentHashMap<String, Int>()

    private fun flags(id: String): Int = FLAGS[id] ?: FLAGS.getOrPut(id) {
        (if (NOT_SOLID.none { it.containsMatchIn(id) }) F_SOLID else 0) or
            (if (STOPS_ANYWAY.containsMatchIn(id)) F_STOPS_ANYWAY else 0) or
            (if (NEVER_STOPS.containsMatchIn(id)) F_NEVER_STOPS else 0) or
            (if (NO_FLOOR.containsMatchIn(id)) F_NO_FLOOR else 0) or
            (if (CHEST.containsMatchIn(id)) F_CHEST else 0)
    }
}
