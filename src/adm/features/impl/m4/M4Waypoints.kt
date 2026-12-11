package com.adm.features.impl.m4

import com.adm.AdmMod.mc
import com.adm.clickgui.settings.RenderableSetting.Companion.withDependency
import com.adm.clickgui.settings.impl.BooleanSetting
import com.adm.clickgui.settings.impl.SelectorSetting
import com.adm.events.RenderExtractEvent
import com.adm.events.core.on
import com.adm.features.Category
import com.adm.features.Module
import com.adm.utils.Colors
import com.adm.utils.render.BoxStyle
import com.adm.utils.render.drawSegments
import com.adm.utils.render.drawStyledBox
import com.adm.utils.skyblock.dungeon.DungeonClass
import com.engineerclient.thorn.BearTrail
import com.engineerclient.thorn.Thorn
import net.minecraft.core.BlockPos
import net.minecraft.util.Mth
import net.minecraft.world.phys.AABB
import net.minecraft.world.phys.Vec3
import kotlin.math.atan2
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

object M4Waypoints : Module(
    name = "M4 Waypoints",
    category = Category.M4,
    description = "Bear, bow, leaf, decoy and cave spots."
) {
    private val style by SelectorSetting("Waypoint Style", BoxStyle.OUTLINE, desc = "Style of the waypoint boxes.")
    private val bearSpot by BooleanSetting("Bear Spot", true, desc = "Where the bear spawns: red while it spawns, green when you look at it, gold when close enough to melee.")
    private val bearSpotMage by BooleanSetting("Bear Spot Only On Mage", true, desc = "Only shows the bear spot on Mage.").withDependency { bearSpot }
    private val bowSpot by BooleanSetting("Bow Spot", true, desc = "Rings where bows lie and where the next one drops.")
    private val bowSpotTank by BooleanSetting("Bow Spot Only On Tank", true, desc = "Only shows the bow spots on Tank.").withDependency { bowSpot }
    private val leaf by BooleanSetting("Leaf", true, desc = "Leaf spots. Other classes: the second leaf all boss. Healer: the first, then the second once you etherwarp onto the first.")
    private val decoySpot by BooleanSetting("Decoy Spot", true, desc = "The best decoy spot left, until the first bear spawns.")
    private val caveSpot by BooleanSetting("Cave Spot", true, desc = "Where to right click for cave, for bears 4 and 5.")
    private val spawnSpots by BooleanSetting("Spawn Spots", false, desc = "Marks where cows, sheep and wolves spawn.")

    private val BOW_DROPS = arrayOf(
        Vec3(5.0, 69.0, 4.0), Vec3(9.0, 69.0, 14.0), Vec3(16.0, 70.0, 7.0), Vec3(-2.0, 69.0, 0.0), Vec3(23.0, 69.0, 15.0),
        Vec3(3.0, 69.0, 21.0), Vec3(25.0, 69.0, 3.0), Vec3(24.0, 69.0, 25.0), Vec3(-2.0, 69.0, -6.0), Vec3(5.0, 71.0, -11.0),
        Vec3(12.0, 69.0, -4.0), Vec3(-1.0, 69.0, 11.0), Vec3(-18.0, 69.0, 6.0), Vec3(-15.0, 69.0, 24.0), Vec3(24.0, 69.0, -15.0),
        Vec3(-15.0, 69.0, -16.0), Vec3(-7.0, 69.0, 28.0), Vec3(0.0, 69.0, -15.0)
    )
    // index = decoy spot (M4.decoyIndex)
    private val CAVE_BOXES = arrayOf(Vec3(28.0, 75.5, 28.0), Vec3(28.0, 75.5, 28.0), Vec3(29.0, 75.5, 29.0), Vec3(29.0, 75.5, 29.0), Vec3(20.0, 76.5, 30.0), Vec3(29.0, 76.5, 22.0))
        .map { AABB(it.x, it.y, it.z, it.x + 1, it.y, it.z + 1) }
    private val LEAVES = arrayOf(BlockPos(-5, 83, 27), BlockPos(27, 81, 18))
    private val LEAF_BOXES = Array(LEAVES.size) { AABB(LEAVES[it]) }
    // boss.thorn.spirits: cow/sheep wall spots (y 79) and wolf floor spots (y 69)
    private val SPAWN_BOXES = (listOf(32 to 2, 32 to 8, 2 to 32, 8 to 32, -22 to 2, -22 to 8, 2 to -22, 8 to -22).map { (x, z) -> AABB(x.toDouble(), 79.0, z.toDouble(), x + 1.0, 80.0, z + 1.0) } +
        listOf(28 to 28, 37 to 5, -18 to 28, 28 to -18, -18 to -18, -27 to 5).map { (x, z) -> AABB(x.toDouble(), 69.0, z.toDouble(), x + 1.0, 70.0, z + 1.0) }).toTypedArray()

    private var leafStep = 0
    private var bearX = 5.5
    private var bearZ = 5.5
    private var bearBox = bearBox(5.5, 5.5)
    private fun bearBox(x: Double, z: Double) = AABB(x - 0.3, 69.85, z - 0.3, x + 0.3, 71.65, z + 0.3)

    fun reset() { leafStep = 0; bearX = 5.5; bearZ = 5.5; bearBox = bearBox(5.5, 5.5) }

    fun tick() {
        if (!enabled) return
        val th = M4.thornEntity
        if (th != null) {
            if (!Thorn.spawning) {
                // before a spawn: 0.7 from the middle at Thorn's angle (boss.thorn.bear: within 0.3 for 59%)
                val a = atan2(th.z - 5.5, th.x - 5.5)
                setBear(5.5 + 0.7 * cos(a), 5.5 + 0.7 * sin(a))
            } else BearTrail.prediction?.let { setBear(it.x, it.z) }
        }
        if (leaf && M4.isClass(DungeonClass.HEALER)) checkLeaves()
    }

    private fun setBear(x: Double, z: Double) {
        if (x == bearX && z == bearZ) return
        bearX = x; bearZ = z; bearBox = bearBox(x, z)
    }

    // Etherwarp puts you on top of the block: standing on a leaf marks it, and any before it, reached.
    private fun checkLeaves() {
        if (leafStep >= LEAVES.size) return
        val p = mc.player ?: return
        if (!p.onGround()) return
        val x = Mth.floor(p.x); val y = Mth.floor(p.y) - 1; val z = Mth.floor(p.z)
        for (i in leafStep until LEAVES.size) if (LEAVES[i].x == x && LEAVES[i].y == y && LEAVES[i].z == z) leafStep = i + 1
    }

    // How far along your look the box is, -1 if you aren't looking at it.
    private fun lookDistance(box: AABB): Double {
        val p = mc.player ?: return -1.0
        val yaw = Math.toRadians(p.yRot.toDouble()); val pitch = Math.toRadians(p.xRot.toDouble())
        val d = doubleArrayOf(-sin(yaw) * cos(pitch), -sin(pitch), cos(yaw) * cos(pitch))
        val o = doubleArrayOf(p.x, p.eyeY, p.z)
        val lo = doubleArrayOf(box.minX, box.minY, box.minZ); val hi = doubleArrayOf(box.maxX, box.maxY, box.maxZ)
        var near = Double.NEGATIVE_INFINITY; var far = Double.POSITIVE_INFINITY
        for (a in 0..2) {
            if (d[a] == 0.0) { if (o[a] < lo[a] || o[a] > hi[a]) return -1.0; continue }
            val t1 = (lo[a] - o[a]) / d[a]; val t2 = (hi[a] - o[a]) / d[a]
            near = max(near, min(t1, t2)); far = min(far, max(t1, t2))
        }
        if (near > far || far < 0) return -1.0
        return max(near, 0.0)
    }

    // Ring segments per spot, built once: spots don't move.
    private const val RING_SEGMENTS = 32
    private val RING_COS = DoubleArray(RING_SEGMENTS + 1) { 1.5 * cos(2 * Math.PI * it / RING_SEGMENTS) }
    private val RING_SIN = DoubleArray(RING_SEGMENTS + 1) { 1.5 * sin(2 * Math.PI * it / RING_SEGMENTS) }
    private class Ring(val x: Double, val y: Double, val z: Double) {
        val coords = DoubleArray(RING_SEGMENTS * 6).also { c ->
            var n = 0
            for (i in 0 until RING_SEGMENTS) {
                c[n++] = x + RING_COS[i]; c[n++] = y; c[n++] = z + RING_SIN[i]
                c[n++] = x + RING_COS[i + 1]; c[n++] = y; c[n++] = z + RING_SIN[i + 1]
            }
        }
    }
    private val rings = ArrayList<Ring>()

    fun clearRings() = rings.clear()

    private fun RenderExtractEvent.ring(x: Double, y: Double, z: Double) {
        var ring: Ring? = null
        for (r in rings) if (r.x == x && r.y == y && r.z == z) { ring = r; break }
        if (ring == null) {
            // a moving stand would add one per spot it passes
            if (rings.size >= 64) rings.clear()
            ring = Ring(x, y, z).also { rings.add(it) }
        }
        drawSegments(ring.coords, ring.coords.size, Colors.MINECRAFT_GREEN.rgba, true)
    }

    init {
        on<RenderExtractEvent>(gate = com.adm.events.core.GateState.BOSS) { // gate: M4.active is only true between M4.enterBoss and clearEntities (SubscribeWhile on floor 4 && inBoss), no side effects before
            if (!M4.active) return@on
            if (bearSpot && (!bearSpotMage || M4.isClass(DungeonClass.MAGE))) {
                val color = if (!Thorn.holding) Colors.MINECRAFT_BLUE else {
                    val d = lookDistance(bearBox)
                    when { d < 0 || d > 100 -> Colors.MINECRAFT_RED; d <= 3 -> Colors.MINECRAFT_GOLD; else -> Colors.MINECRAFT_GREEN }
                }
                drawStyledBox(bearBox, color, style, true)
            }
            if (bowSpot && (!bowSpotTank || M4.isClass(DungeonClass.TANK))) {
                for (s in M4.bows) ring(s.x - 0.5, ceil(s.y), s.z - 0.5)
                if (M4.bows.isEmpty() || Thorn.holding) {
                    val b = M4.bearEntity
                    var next = BOW_DROPS[0]
                    // the next bow drops at the spot nearest the bear
                    if (b != null && Thorn.alive) {
                        var best = Double.MAX_VALUE
                        for (s in BOW_DROPS) { val d = (s.x - b.x) * (s.x - b.x) + (s.z - b.z) * (s.z - b.z); if (d < best) { best = d; next = s } }
                    }
                    ring(next.x, next.y, next.z)
                }
            }
            if (leaf) {
                if (M4.isClass(DungeonClass.HEALER)) { if (leafStep < LEAVES.size) drawStyledBox(LEAF_BOXES[leafStep], Colors.MINECRAFT_LIGHT_PURPLE, style, false) }
                else drawStyledBox(LEAF_BOXES[1], Colors.MINECRAFT_GREEN, style, false)
            }
            if (spawnSpots) for (b in SPAWN_BOXES) drawStyledBox(b, Colors.MINECRAFT_GRAY, BoxStyle.OUTLINE, true)
            val decoy = M4.decoyBox ?: return@on
            if (decoySpot && Thorn.spawns == 0) drawStyledBox(decoy, Colors.MINECRAFT_RED, style, true)
            val cave = CAVE_BOXES.getOrNull(M4.decoyIndex)
            if (caveSpot && cave != null && Thorn.starts in 4..5) drawStyledBox(cave, Colors.MINECRAFT_RED, style, true)
        }
    }
}
