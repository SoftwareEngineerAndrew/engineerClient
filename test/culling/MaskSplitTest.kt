package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import org.joml.Matrix4f
import org.joml.Vector3f
import org.objectweb.asm.ClassReader
import org.objectweb.asm.tree.ClassNode
import org.objectweb.asm.tree.MethodInsnNode
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// The chunk mask is split: a view-independent graph mask (Sodium's graph, pre-mesh, stale-graph fallback) and the exact view
// mask (render lists). A turn must not touch the graph; the view mask must stay inside it.
class MaskSplitTest {
    private val n = DungeonFrame.TILES

    private fun randomLinks(r: Random): Array<Link> {
        val kinds = Link.values()
        return Array(Links.COUNT) { kinds[r.nextInt(kinds.size)] }
    }

    private fun view(x: Double, y: Double, z: Double, yawRad: Double, pitchRad: Double, fov: Float): ViewMatrix {
        val dir = Vector3f((Math.sin(yawRad) * Math.cos(pitchRad)).toFloat(), Math.sin(pitchRad).toFloat(), (Math.cos(yawRad) * Math.cos(pitchRad)).toFloat())
        val m = Matrix4f().perspective(Math.toRadians(fov.toDouble()).toFloat(), 16f / 9f, 0.05f, 1000f).lookAlong(dir, Vector3f(0f, 1f, 0f))
        return ViewMatrix().also { it.set(m, x, y, z) }
    }

    @Test
    fun graphMaskContainsEveryViewAndIgnoresDirection() {
        val r = Random(7)
        val solver = PortalRule.Solver()
        repeat(300) {
            val links = randomLinks(r)
            val x = DungeonFrame.ORIGIN + r.nextDouble() * DungeonFrame.PITCH * n
            val z = DungeonFrame.ORIGIN + r.nextDouble() * DungeonFrame.PITCH * n
            val y = 69.0 + r.nextDouble() * 3
            val closed = r.nextBoolean()
            val graph = solver.connectedAt(x, y, z, closed, true, null, Long.MIN_VALUE, Int.MAX_VALUE) { links[it] }
            val steps = r.nextInt(0, 6)
            val graphLegacy = solver.connectedAt(x, y, z, closed, true, null, Long.MIN_VALUE, steps) { links[it] }
            repeat(8) {
                val yaw = r.nextDouble() * Math.PI * 2
                val v = view(x, y, z, yaw, (r.nextDouble() - 0.5) * 2.5, 30f + r.nextFloat() * 90f)
                val exact = solver.relevantAtView(v, true, closed, true, null, Long.MIN_VALUE) { links[it] }
                assertEquals(0L, exact and graph.inv(), "exact view outside the graph mask")
                assertEquals(graph == 0L, exact == 0L)
                val legacy = solver.relevantAt(x, y, z, Math.toDegrees(yaw).toFloat(), 0f, 70f, 16f / 9f, true, closed, true, null) { links[it] }
                val saved = CullTunables.maxSteps
                CullTunables.maxSteps = steps
                try {
                    val capped = solver.relevantAt(x, y, z, Math.toDegrees(yaw).toFloat(), 0f, 70f, 16f / 9f, true, closed, true, null) { links[it] }
                    assertEquals(0L, capped and graphLegacy.inv(), "legacy view outside the hop-capped graph mask")
                } finally {
                    CullTunables.maxSteps = saved
                }
                assertEquals(0L, legacy and graph.inv())
            }
        }
    }

    @Test
    fun viewOnlyChangeLeavesTheGraphEpochAndGrowthAlone() {
        val a = CullMask(TileRule.bit(1, 1) or TileRule.bit(2, 1) or TileRule.bit(3, 1))
        val v1 = CullMask(TileRule.bit(1, 1))
        val v2 = CullMask(TileRule.bit(1, 1) or TileRule.bit(2, 1))
        try {
            CullState.setMasks(a, v1)
            val epoch = CullState.maskEpoch
            val growth = CullState.growthEpoch
            val view = CullState.viewEpoch
            CullState.setMasks(a, v2)
            assertEquals(epoch, CullState.maskEpoch)
            assertEquals(growth, CullState.growthEpoch)
            assertEquals(view + 1, CullState.viewEpoch)
            assertTrue(CullState.cullsColumnQuiet(CullMask.chunks(1).first, CullMask.chunks(5).first))
            assertFalse(CullState.cullsColumnQuiet(CullMask.chunks(3).first + 1, CullMask.chunks(1).first + 1))
            // graph growth (door opened) arms the stale-graph fallback
            CullState.setMasks(CullMask(a.tiles or TileRule.bit(4, 1)), v2)
            assertEquals(epoch + 1, CullState.maskEpoch)
            assertEquals(CullState.maskEpoch, CullState.growthEpoch)
            assertEquals(TileRule.bit(4, 1), CullState.grownTiles)
        } finally {
            CullState.clear()
        }
    }

    @Test
    fun hiddenSpanTableMatchesKeepsSpan() {
        val r = Random(3)
        val out = BooleanArray(CullState.SPANS * CullState.SPANS)
        repeat(50) {
            val m = r.nextLong() and ((1L shl 36) - 1) or 1L
            CullState.hiddenSpans(m, out)
            for (x0 in 0 until n) for (x1 in x0 until n) for (z0 in 0 until n) for (z1 in z0 until n) {
                val sx = x0 * n + x1; val sz = z0 * n + z1
                assertEquals(!CullState.keepsSpan(m, sx, sz), out[sx * CullState.SPANS + sz])
            }
        }
    }

    // the quad draws between the last and the current tick position: a particle leaving a shown tile is kept until both
    // ends are hidden
    @Test
    fun particlePathSpanKeepsEitherEnd() {
        val shown = TileRule.bit(1, 1)
        val inShown = DungeonFrame.tileMin(1) + 20.0
        val inHidden = DungeonFrame.tileMin(2) + 10.0
        val z = DungeonFrame.tileMin(1) + 10.0
        assertTrue(CullState.keepsSpan(shown, TileRule.pathSpan(inShown, inHidden), TileRule.pathSpan(z, z)))
        assertTrue(CullState.keepsSpan(shown, TileRule.pathSpan(inHidden, inShown), TileRule.pathSpan(z, z)))
        assertFalse(CullState.keepsSpan(shown, TileRule.pathSpan(inHidden, inHidden + 1), TileRule.pathSpan(z, z)))
        // a jump across a whole tile still keeps the shown tile in between
        val farHidden = DungeonFrame.tileMin(3) + 10.0
        assertTrue(CullState.keepsSpan(TileRule.bit(2, 1), TileRule.pathSpan(inShown, farHidden), TileRule.pathSpan(z, z)))
        val r = Random(11)
        repeat(2000) {
            val a = DungeonFrame.ORIGIN - 10 + r.nextDouble() * 210
            val b = a + (r.nextDouble() - 0.5) * 8
            val s = TileRule.pathSpan(a, b)
            val lo = Math.floor(minOf(a, b)).toInt(); val hi = Math.floor(maxOf(a, b)).toInt()
            if (s < 0) return@repeat
            for (bx in lo..hi) {
                val t = TileRule.span(bx)
                assertTrue(t >= 0 && t / n >= s / n && t % n <= s % n, "block $bx outside path span")
            }
        }
    }

    private fun node(name: String) = ClassNode().also {
        ClassReader(javaClass.classLoader.getResourceAsStream(name.replace('.', '/') + ".class")!!.readBytes()).accept(it, 0)
    }

    @Test
    fun particleFieldsAndShadowPassChecksArePinned() {
        val particle = node("net.minecraft.client.particle.Particle")
        for (f in listOf("xo", "zo", "x", "y", "z")) assertTrue(particle.fields.any { it.name == f && it.desc == "D" }, "Particle.$f")
        fun calls(cls: String, method: String) = node(cls).methods.filter { it.name == method }
            .flatMap { m -> m.instructions.toArray().filterIsInstance<MethodInsnNode>().map { it.owner + "." + it.name } }
        val frame = calls("com.engineerclient.mixin.sodium.ChunkCullingFrameMixin", "ec\$chunkCulling")
        assertTrue(frame.indexOf("com/engineerclient/performance/ChunkBuildState.shadowPass") in 0 until frame.indexOf("com/engineerclient/culling/ChunkCulling.frame"))
        assertTrue("com/engineerclient/performance/ChunkBuildState.shadowPass" in calls("com.engineerclient.culling.CullState", "culls"))
        assertTrue("com/engineerclient/performance/ChunkBuildState.shadowPass" in calls("com.engineerclient.culling.DungeonCullEngine", "updateFromCamera"))
    }
}
