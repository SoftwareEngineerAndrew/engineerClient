package com.engineerclient.culling

import com.engineerclient.dungeonpack.pack.DungeonFrame
import org.joml.Matrix4f
import org.joml.Vector3f
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

// Sightlines use the rendered view: a doorway at the edge of a sprint/speed-widened FOV keeps the room behind it, which the
// option FOV + Extra FOV path dropped; and the exact path keeps nothing past the real screen edge.
class ExactViewTest {
    private val links = Array(Links.COUNT) { Link.GAP }.also { it[Links.index('S', 1, 2)] = Link.OPEN_DOOR }
    private val cx = DungeonFrame.tileMin(1) + 15.5
    private val cz = DungeonFrame.tileMin(2) + 15.5
    private val behind = TileRule.bit(1, 3)

    // camera turned by `deg` from +z toward +x, square window, vertical FOV `fov`
    private fun exact(deg: Double, fov: Float): Long {
        val r = Math.toRadians(deg)
        val m = Matrix4f().perspective(Math.toRadians(fov.toDouble()).toFloat(), 1f, 0.05f, 1000f)
            .lookAlong(Vector3f(Math.sin(r).toFloat(), 0f, Math.cos(r).toFloat()), Vector3f(0f, 1f, 0f))
        val v = ViewMatrix().also { it.set(m, cx, 70.0, cz) }
        return PortalRule.Solver().relevantAtView(v, true, true, true, null, Long.MIN_VALUE) { links[it] }
    }

    private fun legacy(deg: Double, optionFov: Float): Long =
        PortalRule.Solver().relevantAt(cx, 70.0, cz, (-deg).toFloat(), 0f, optionFov, 1f, true, true, true, null) { links[it] }

    @Test
    fun widenedFovKeepsTheRoomAtTheScreenEdge() {
        // option 70 x FOV modifier 1.5 = 105: the door's nearest corner is 57 - 5.9 = 51.1 deg off centre, inside 52.5
        assertTrue(exact(57.0, 105f) and behind != 0L)
        assertEquals(0L, legacy(57.0, 70f) and behind)
    }

    @Test
    fun exactPathDropsWhatIsOffScreen() {
        assertEquals(0L, exact(60.0, 105f) and behind)
        assertTrue(exact(0.0, 70f) and behind != 0L)
    }

    @Test
    fun viewKeyChangesWithEveryMatrixBit() {
        val a = ViewMatrix().also { it.set(Matrix4f().perspective(1.2f, 1.6f, 0.05f, 100f), 1.0, 2.0, 3.0) }
        val b = ViewMatrix().also { it.copyFrom(a) }
        assertTrue(a.sameAs(b))
        b.set(Matrix4f().perspective(1.2f, 1.7f, 0.05f, 100f), 1.0, 2.0, 3.0)
        assertFalse(a.sameAs(b))
    }

    @Test
    fun maxRoomChangeRecomputesTheTopology() {
        val joined = Array(Links.COUNT) { Link.JOIN }
        val solver = PortalRule.Solver()
        val saved = CullTunables.maxRoom
        try {
            CullTunables.maxRoom = 36
            CullTunables.version++
            assertTrue(solver.relevantAt(cx, 70.0, cz, 0f, 0f, 70f, 1f, true, true, true, null, 7L) { joined[it] } != 0L)
            CullTunables.maxRoom = 8
            CullTunables.version++
            assertEquals(0L, solver.relevantAt(cx, 70.0, cz, 0f, 0f, 70f, 1f, true, true, true, null, 7L) { joined[it] })
        } finally {
            CullTunables.maxRoom = saved
            CullTunables.version++
        }
    }
}
